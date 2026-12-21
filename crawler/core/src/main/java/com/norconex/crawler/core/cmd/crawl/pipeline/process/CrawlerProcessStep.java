/* Copyright 2025-2026 Norconex Inc.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.norconex.crawler.core.cmd.crawl.pipeline.process;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.apache.commons.collections4.CollectionUtils;

import com.norconex.crawler.core.cluster.pipeline.BaseStep;
import com.norconex.crawler.core.cluster.pipeline.Step;
import com.norconex.crawler.core.cmd.crawl.ProcessingHaltedException;
import com.norconex.crawler.core.doc.CrawlerDocContext;
import com.norconex.crawler.core.doc.CrawlerDocMetaConstants;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.ledger.CrawlerEntry;
import com.norconex.crawler.core.ledger.ProcessingOutcome;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.core.session.CrawlerState;
import com.norconex.crawler.core.util.LogUtil;
import com.norconex.importer.doc.Doc;

import lombok.EqualsAndHashCode;
import lombok.extern.slf4j.Slf4j;

/**
 * Main crawler task, getting references from the crawl queue, fetch them,
 * and process them until the queue is empty.
 */
@Slf4j
@EqualsAndHashCode
public class CrawlerProcessStep extends BaseStep {

    /**
     * What the queue is processed for. Either way, an entry is only deleted
     * when it was queued for deletion ({@link CrawlerEntry#isDeleted()}),
     * and crawled otherwise.
     */
    public enum ProcessQueueAction {
        /** Crawling, within the configured limits. */
        CRAWL_ALL,
        /**
         * Deleting orphans queued for deletion, regardless of maximum
         * documents or crawl duration. Skipped when none were queued.
         */
        DELETE_ORPHANS
    }

    /**
     * Run attribute holding how many orphans were queued for deletion in
     * this run, for the step deleting them to know whether to run at all.
     */
    public static final String ATTR_ORPHANS_QUEUED_FOR_DELETION =
            "orphans-queued-for-deletion";

    private final ProcessQueueAction queueAction;
    private BatchDispatcher batchDispatcher;
    // Keep a reference to the session so getProgress() can compute
    // cluster-wide progress
    @EqualsAndHashCode.Exclude
    private final AtomicReference<CrawlerSession> sessionRef =
            new AtomicReference<>();

    public CrawlerProcessStep(String id, ProcessQueueAction queueAction) {
        super(id);
        this.queueAction = queueAction;
    }

    @Override
    public void execute(CrawlerSession session) {
        // store session for progress computations
        sessionRef.set(session);
        var ctx = session.getCrawlContext();
        if (isStopRequested()) {
            return;
        }
        if (queueAction == ProcessQueueAction.DELETE_ORPHANS
                && session.getCrawlRunAttributes().getInteger(
                        ATTR_ORPHANS_QUEUED_FOR_DELETION) <= 0) {
            // What the queue holds was not queued for deletion: there is
            // nothing for this step to do.
            LOG.info("No orphans were queued for deletion.");
            return;
        }
        LOG.info("Processing crawler queue...");
        var cfg = ctx.getCrawlConfig();

        var numThreads = cfg.getNumThreads();

        batchDispatcher = BatchDispatcher.builder()
                .maxBatchSize(cfg.getMaxQueueBatchSize())
                .lowWatermark(Math.max(1,
                        cfg.getMaxQueueBatchSize() / 5))
                .session(session)
                .build();

        var threadFactory = ctx.getThreadFactoryCreator()
                .create(session.getCrawlerId());
        var slots = IntStream.range(0, numThreads)
                .mapToObj(CrawlSlot::new)
                .toList();
        try (var watcher = new DocumentTimeoutWatcher(session, slots,
                slot -> startSlotThread(session, slot, threadFactory),
                cfg.getDocumentTimeout())) {
            slots.forEach(
                    slot -> startSlotThread(session, slot, threadFactory));
            CompletableFuture.allOf(slots.stream()
                    .map(CrawlSlot::getDone)
                    .toArray(CompletableFuture[]::new))
                    .join();
        }
    }

    // Starts a thread processing the queue for a slot, also to replace one
    // stuck on a document. Daemon: a thread stuck for good must not keep
    // the JVM from exiting.
    private void startSlotThread(CrawlerSession session, CrawlSlot slot,
            ThreadFactory threadFactory) {
        var thread = threadFactory.newThread(() -> runSlot(session, slot));
        thread.setDaemon(true);
        slot.setOwner(thread);
        thread.start();
    }

    private void runSlot(CrawlerSession session, CrawlSlot slot) {
        try {
            processQueue(session, slot);
        } catch (Exception e) {
            LOG.error("Problem running task {} {}.",
                    "crawl-" + session.getCrawlerId(), slot.getIndex(), e);
            if (slot.isOwnedByCurrentThread()) {
                slot.getDone().completeExceptionally(
                        new CompletionException(e));
            }
        } finally {
            // A thread replaced while stuck leaves the slot to its successor.
            if (slot.isOwnedByCurrentThread()) {
                slot.getDone().complete(null);
            }
        }
    }

    @Override
    public Step.StepProgress getProgress() {
        // Only compute for active session; otherwise unknown
        var s = sessionRef.get();
        if (s == null) {
            return null;
        }
        var ledger = s.getCrawlContext().getCrawlEntryLedger();
        var processed = ledger.getProcessedCount();
        var queued = ledger.getQueuedEntryCount();
        var denom = processed + queued;
        var progress =
                denom <= 0 ? 0.0f
                        : (float) (processed
                                / (double) denom);
        var msg = "processed=" + processed + ", queued=" + queued;
        return new Step.StepProgress(progress, msg);
    }

    //TODO get a batch of URLs (up to X, configurable)
    //TODO have coordinator periodically cleanup staled references via
    // scheduler (or after each X docs?).

    // just invoked in its own thread
    void processQueue(CrawlerSession session, CrawlSlot slot) {
        var threadIndex = slot.getIndex();
        var nodeName = session.getCluster().getLocalNode()
                .getNodeName();
        LOG.debug("[{}] processQueue(threadIndex={}) starting.",
                nodeName, threadIndex);
        LOG.debug("[{}] initial queueCount={} processingCount={} "
                + "processedCount= {}.",
                nodeName,
                session.getCrawlContext().getCrawlEntryLedger()
                        .getQueuedEntryCount(),
                session.getCrawlContext().getCrawlEntryLedger()
                        .getProcessingCount(),
                session.getCrawlContext().getCrawlEntryLedger()
                        .getProcessedCount());
        LOG.debug("Crawler thread #{} starting...", threadIndex);
        Thread.currentThread()
                .setName(session.getCrawlerId() + "#"
                        + threadIndex);
        LogUtil.setMdcCrawlerId(session.getCrawlerId());

        try {
            var activityChecker = new CrawlerActivityChecker(
                    session,
                    queueAction == ProcessQueueAction.DELETE_ORPHANS);
            while (!isStopRequested() && slot.isOwnedByCurrentThread()) {
                if (!activityChecker.canContinue()) {
                    LOG.trace("[{}] processQueue(threadIndex={}) "
                            + "stopping: canContinue() is false.",
                            nodeName, threadIndex);
                    break;
                }
                if (!processNextInQueue(session, activityChecker, slot)) {
                    LOG.trace("[{}] processQueue(threadIndex={}) "
                            + "stopping: processNextInQueue returned false.",
                            nodeName, threadIndex);
                    break;
                }
            }
            if (LOG.isDebugEnabled()) {
                LOG.debug("[{}] processQueue(threadIndex={}) exiting. "
                        + "queueCount={} processingCount={} processedCount={}.",
                        nodeName, threadIndex,
                        session.getCrawlContext()
                                .getCrawlEntryLedger()
                                .getQueuedEntryCount(),
                        session.getCrawlContext()
                                .getCrawlEntryLedger()
                                .getProcessingCount(),
                        session.getCrawlContext()
                                .getCrawlEntryLedger()
                                .getProcessedCount());
            }
        } catch (com.hazelcast.core.HazelcastInstanceNotActiveException e) {
            LOG.info("Hazelcast instance became inactive while processing "
                    + "queue on node {}. Treating as graceful stop.",
                    nodeName);
        } catch (Exception e) {
            LOG.error("Problem in thread execution.", e);
        }
    }

    private boolean processNextInQueue(
            CrawlerSession session,
            CrawlerActivityChecker activityChecker,
            CrawlSlot slot) {

        var crawlCtx = session.getCrawlContext();
        var docProcessCtx = new ProcessContext().crawlSession(session);
        var nodeName = session.getCluster().getLocalNode()
                .getNodeName();
        DocumentInProcess inProcess = null;
        try {
            var currentEntry = batchDispatcher.take();

            if (LOG.isTraceEnabled()) {
                LOG.trace("[{}] processNextInQueue pulled entry {}.",
                        nodeName,
                        currentEntry == null
                                ? "<null>"
                                : currentEntry.getReference());
            }

            if (currentEntry == null) {
                LOG.trace("[{}] processNextInQueue got null entry from "
                        + "dispatcher. Checking isActive()...",
                        nodeName);
                var active = activityChecker.isActive();
                LOG.trace("[{}] activityChecker.isActive() returned {}.",
                        nodeName, active);
                return active;
            }

            LOG.trace("[{}] processNextInQueue processing ref={}.",
                    nodeName,
                    currentEntry.getReference());

            inProcess = DocumentInProcess.begin(
                    crawlCtx.getCrawlEntryLedger(), currentEntry,
                    session.getCluster().isClustered());
            slot.setCurrent(inProcess);

            var doc = new Doc(currentEntry.getReference()); //NOSONAR
            CrawlerEntry previousEntry = null;
            if (session.isIncremental()) {
                previousEntry = crawlCtx
                        .getCrawlEntryLedger()
                        .getBaselineEntry(currentEntry
                                .getReference())
                        .orElse(null);
            }

            doc.getMetadata().set(
                    CrawlerDocMetaConstants.IS_DOC_NEW,
                    previousEntry == null);

            var docContext = CrawlerDocContext.builder()
                    .currentCrawlEntry(currentEntry)
                    .previousCrawlEntry(previousEntry)
                    .doc(doc)
                    .build();
            docProcessCtx.docContext(docContext);

            // Before document processing
            if (doc != null) {
                session.fire(CrawlerEvent.builder()
                        .name(CrawlerEvent.DOCUMENT_PROCESSING_BEGIN)
                        .crawlSession(session)
                        .source(doc)
                        .build());
            }

            // Only what was queued for deletion is deleted. Anything else is
            // what a crawl left unvisited: deleting it would wipe documents
            // that may well still exist.
            if (currentEntry.isDeleted()) {
                ProcessDelete.execute(docProcessCtx);
            } else {
                if (activityChecker.isDeleting()) {
                    LOG.warn("Reference not queued for deletion found while "
                            + "deleting orphans; crawling it instead: {}",
                            currentEntry.getReference());
                }
                ProcessUpsert.execute(docProcessCtx);
            }

            // After document processing
            var processedDoc = docProcessCtx.docContext().getDoc();
            if (processedDoc != null) {
                session.fire(CrawlerEvent.builder()
                        .name(CrawlerEvent.DOCUMENT_PROCESSING_END)
                        .crawlSession(session)
                        .source(processedDoc)
                        .build());
            }
            return true;
        } catch (ProcessingHaltedException e) {
            // Logged already. Left in PROCESSING state, for the crawl session
            // to resume with it.
            LOG.debug("Not processed further: {}", e.getMessage());
            docProcessCtx.finalized(true);
            return false;
        } catch (Exception e) {
            if (inProcess != null && inProcess.isTimedOut()) {
                // Given up on: recorded as such already. Most likely what
                // was interrupted to free this thread.
                LOG.debug("Processing of {} ended after being given up on: "
                        + "{}", inProcess.getReference(), e.toString());
                return true;
            }
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // If stop was requested while a document was being processed,
            // leave it in PROCESSING state rather than finalizing it as
            // PROCESSED-ERROR. This allows requeueProcessingEntries() to
            // correctly restore it to QUEUED on the next resume.
            var stopInProgress = isStopRequested()
                    || session.getCrawlState() == CrawlerState.STOPPED;
            if (stopInProgress
                    && docProcessCtx.docContext() != null) {
                LOG.info("Stop requested during processing of '{}'; "
                        + "leaving in PROCESSING state for resume.",
                        docProcessCtx.docContext()
                                .getReference());
                docProcessCtx.finalized(true);
                return false;
            }
            if (handleExceptionAndCheckIfStopCrawler(
                    session, docProcessCtx, e)) {
                session.getCluster().stop();
                return false;
            }
        } finally {
            try {
                ProcessFinalize.execute(docProcessCtx);
            } catch (ProcessingHaltedException e) {
                LOG.debug("Not finalized: {}", e.getMessage());
                docProcessCtx.finalized(true);
            } finally {
                if (inProcess != null) {
                    slot.clearCurrent(inProcess);
                    inProcess.end();
                    if (inProcess.isTimedOut()) {
                        // The interrupt meant for this document must not cut
                        // short the next one.
                        Thread.interrupted();
                    }
                }
            }
        }
        return true;
    }

    // true to stop crawler
    private boolean handleExceptionAndCheckIfStopCrawler(
            CrawlerSession session,
            ProcessContext docProcessCtx, Exception e) {

        var crawlCtx = session.getCrawlContext();

        //TODO check nested exception for a match.

        var stopTheCrawler = true;
        // if an exception was thrown and there is no CrawlDocRecord we
        // stop the crawler since it means we can't no longer read for the
        // queue, and we can no longer fetch a next document, possibly leading
        // to an infinite loop if it keeps trying and failing.
        var docContext = docProcessCtx.docContext();
        if (docContext == null) {
            LOG.error("An unrecoverable error was detected. The crawler will "
                    + "stop.", e);
            crawlCtx.getEventManager().fire(
                    CrawlerEvent.builder()
                            .name(CrawlerEvent.CRAWLER_ERROR)
                            .source(session)
                            .exception(e)
                            .build());
            return stopTheCrawler;
        }

        docContext.getCurrentCrawlEntry()
                .setProcessingOutcome(ProcessingOutcome.ERROR);
        if (LOG.isDebugEnabled()) {
            LOG.info("Could not process document: {} ({})",
                    docProcessCtx.docContext()
                            .getReference(),
                    e.getMessage(),
                    e);
        } else {
            LOG.info("Could not process document: {} ({})",
                    docProcessCtx.docContext()
                            .getReference(),
                    e.getMessage());
        }
        crawlCtx.getEventManager().fire(
                CrawlerEvent.builder()
                        .name(CrawlerEvent.REJECTED_ERROR)
                        .source(session)
                        .crawlEntry(docContext
                                .getCurrentCrawlEntry())
                        .exception(e)
                        .build());
        try {
            ProcessFinalize.execute(docProcessCtx);
        } catch (ProcessingHaltedException halted) {
            // Logged already, and the crawler is stopping.
            return stopTheCrawler;
        }

        // Rethrow exception if we want the crawler to stop
        var exceptionClasses = crawlCtx.getCrawlConfig()
                .getStopOnExceptions();
        if (CollectionUtils.isNotEmpty(exceptionClasses)) {
            for (Class<? extends Exception> c : exceptionClasses) {
                if (c.isAssignableFrom(e.getClass())) {
                    LOG.error("Encountered a crawler-stopping exception as "
                            + "per configuration.",
                            e);
                    return stopTheCrawler;
                }
            }
        }
        LOG.error("""
                Encountered the following crawler exception and attempting\s\
                to ignore it. To force the crawler to stop upon encountering\s\
                this exception, use the "stopOnExceptions" feature\s\
                of your crawler config.""", e);
        return !stopTheCrawler;
    }
}

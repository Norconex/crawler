/* Copyright 2014-2026 Norconex Inc.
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
package com.norconex.crawler.core;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.norconex.committer.core.Committer;
import com.norconex.commons.lang.bean.jackson.JsonXmlCollection;
import com.norconex.commons.lang.collection.CollectionUtil;
import com.norconex.commons.lang.event.EventListener;
import com.norconex.crawler.core.cluster.ClusterConfig;
import com.norconex.crawler.core.doc.CrawlerDocMetaConstants;
import com.norconex.crawler.core.doc.operations.DocumentConsumer;
import com.norconex.crawler.core.doc.operations.checksum.DocumentChecksummer;
import com.norconex.crawler.core.doc.operations.checksum.MetadataChecksummer;
import com.norconex.crawler.core.doc.operations.checksum.impl.Md5DocumentChecksummer;
import com.norconex.crawler.core.doc.operations.filter.DocumentFilter;
import com.norconex.crawler.core.doc.operations.filter.MetadataFilter;
import com.norconex.crawler.core.doc.operations.filter.ReferenceFilter;
import com.norconex.crawler.core.doc.operations.spoil.SpoiledReferenceStrategizer;
import com.norconex.crawler.core.doc.operations.spoil.impl.GenericSpoiledReferenceStrategizer;
import com.norconex.crawler.core.doc.pipelines.queue.ReferencesProvider;
import com.norconex.crawler.core.event.listeners.StopCrawlerOnMaxEventListener;
import com.norconex.crawler.core.fetch.FetchDirectiveSupport;
import com.norconex.crawler.core.fetch.Fetcher;
import com.norconex.importer.ImporterConfig;

import jakarta.validation.constraints.Min;
import lombok.Data;
import lombok.NonNull;
import lombok.experimental.Accessors;
import lombok.experimental.FieldNameConstants;
import tools.jackson.dataformat.xml.annotation.JacksonXmlElementWrapper;
import tools.jackson.dataformat.xml.annotation.JacksonXmlProperty;

/**
 * <p>
 * Base Crawler configuration. Crawlers usually read this configuration upon
 * starting up. While not always enforced, once execution has started, it
 * should be considered immutable to avoid unexpected behaviors.
 * </p>
 */
@Data
@Accessors(chain = true)
@FieldNameConstants
public class CrawlerConfig {

    /** Default relative directory where generated files are written. */
    public static final Path DEFAULT_WORKDIR = Paths.get("./work");

    public enum OrphansStrategy {
        /**
         * Processing orphans tries to obtain and process them again,
         * normally.
         */
        PROCESS,
        /**
         * Deleting orphans sends them to the Committer for deletions and
         * they are removed from the internal reference cache.
         */
        DELETE,
        /**
         * Ignoring orphans effectively does nothing with them
         * (not deleted, not processed).
         */
        IGNORE
    }

    /**
     * Defines how changes are discovered during a crawl run.
     */
    public enum ChangeDiscovery {
        /**
         * The crawler discovers changes by scanning/walking source inventory.
         * In incremental runs, reference absence can contribute to orphan
         * handling according to configured orphan strategy.
         */
        CRAWLER_SCAN,
        /**
         * The source provides explicit change/delete signals (delta feed).
         * In incremental runs, reference absence is not authoritative and must
         * not be treated as orphan evidence by itself.
         */
        SOURCE_DELTA
    }

    public static final Duration DEFAULT_IDLE_TIMEOUT =
            Duration.ofSeconds(5);
    public static final Duration DEFAULT_DOCUMENT_TIMEOUT =
            Duration.ofHours(1);
    public static final Duration DEFAULT_MIN_PROGRESS_LOGGING_INTERVAL =
            Duration.ofSeconds(30);
    //    /**
    //     * Default port used to communicate via a node for some administrative
    //     * crawler cluster tasks.
    //     */
    //    public static final int DEFAULT_ADMIN_PORT = 27295;

    //--- Properties -----------------------------------------------------------

    /**
     * The crawler unique identifier.
     * Using usual names is perfectly fine (non-alphanumeric characters are OK).
     * It is important for this crawler ID to be unique amongst your
     * crawlers in the same crawl session. On top of avoiding conflicts,
     * it facilitates integration with different systems and facilitates
     * tracking.
     */
    @JsonProperty(required = true)
    private String id;

    @JsonXmlCollection(entryName = "ref")
    private final List<String> startReferences = new ArrayList<>();
    @JsonXmlCollection(entryName = "file")
    private final List<Path> startReferencesFiles = new ArrayList<>();
    @JsonXmlCollection(entryName = "provider")
    private final List<ReferencesProvider> startReferencesProviders =
            new ArrayList<>();

    /**
     * The base directory location where files generated during execution
     * will reside. When {@code null} the collector will use
     * <code>./work</code>, relative to the execution "current" directory.
     */
    private Path workDir = DEFAULT_WORKDIR;

    /**
     * Maximum number of bytes used for memory caching of all reusable streams
     * combined, at any given time, for faster processing. Defaults to 1 GB.
     * File-caching is used when the maximum is reached.
     */
    private long maxStreamCachePoolSize =
            ImporterConfig.DEFAULT_MAX_STREAM_CACHE_POOL_SIZE;

    /**
     * Maximum number of bytes used for memory caching of a single reusable
     * stream, for faster processing. Defaults to 100 MB. File-caching is
     * used when this maximum is reached for a single file, or when the
     * pool maximum size has been reached.
     */
    private long maxStreamCacheSize =
            ImporterConfig.DEFAULT_MAX_STREAM_CACHE_SIZE;

    /**
     * The amount of time to defer the crawler shutdown when it is
     * done executing. This is useful for giving external processes
     * with polling intervals enough time to grab the latest state of
     * the collector before it shuts down.  Default is zero (does not
     * wait to shutdown after completion).
     */
    private Duration deferredShutdownDuration = Duration.ZERO;

    /**
     * The maximum amount of time a crawler is allowed to run. Zero or a
     * negative value means unlimited. Default is zero (unlimited).
     */
    private Duration maxCrawlDuration = Duration.ZERO;

    /**
     * Cluster configuration: how crawl state is stored and shared, and the
     * administrative server used to query and stop a running crawl.
     */
    @NonNull
    @JsonProperty("cluster")
    private ClusterConfig clusterConfig = new ClusterConfig();

    /**
     * Whether the start references should be loaded asynchronously. When
     * <code>true</code>, the crawler will start processing the start
     * references in one or more separate threads as they are added to the
     * queue (as opposed to wait for queue initialization to be complete).
     * While this may speed up crawling, it may have an unexpected effect on
     * accuracy of {@link CrawlerDocMetaConstants#DEPTH}. Use of this option is only
     * recommended when start references take a significant time to load.
     */
    private boolean startReferencesAsync;

    /**
     * The maximum number of threads a crawler can use.
     * Default is 2.
     * <p>
     * When running in a cluster, this value applies <em>per node</em>.
     * For example, setting {@code numThreads} to 4 on a 3-node cluster
     * results in up to 12 concurrent processing threads across the cluster.
     * </p>
     */
    @Min(1)
    private int numThreads = 2;

    /**
     * <p>
     * The maximum number of documents that can be processed in a single
     * crawler run before stopping. Not all processed documents make it to
     * your Committers as some can be rejected.
     * </p>
     * <p>
     * In multi-threaded or clustered environments, the actual number
     * of documents processed may be a bit higher than the specified
     * maximum due to concurrency. Upon reaching the configured maximum,
     * the crawler will finish with its documents actively being processed
     * before stopping.
     * </p>
     * <p>
     * Reaching the maximum value stops the current run, but it does not
     * otherwise consider the crawler session "complete". If there are still
     * queued documents left to process, the session is effectively paused and
     * the next run resumes it, processing an additional number of documents up
     * to the same maximum. This maximum therefore allows crawling one or more
     * sources in chunks, processing a bounded number of documents on each run.
     * When the session fully completes, the next run starts a new crawl
     * session. To prevent resuming a partial crawl session, explicitly clean
     * the crawl store first.
     * </p>
     * <p>
     * For more control on what events may stop the crawler, consider using
     * configuring a {@link StopCrawlerOnMaxEventListener}.
     * </p>
     * <p>
     * Default is -1 (unlimited).
     * </p>
     */
    private int maxDocuments = -1;

    /**
     * The maximum number of references a node will read at once from the queue,
     * to process locally.
     */
    private int maxQueueBatchSize = 50;

    /**
     * The maximum depth the crawler should go. The exact definition of depth
     * is crawler-specific. Examples: levels of sub-directories,
     * number of URL clicks to reach a page, etc. Refer to specific crawler
     * implementation for details. Default is -1 (unlimited).
     */
    private int maxDepth = -1;

    /**
     * The maximum amount of time to wait before shutting down an idle crawler.
     * A crawler is considered idle when its queue is empty and there are
     * no reference being actively processed.
     * Differs from {@link #deferredShutdownDuration} in that additions to
     * the crawler queue will resume the normal processing.
     * A non-zero value can be useful if the crawler queue can be populated
     * by an external process. Defaults to {@link #DEFAULT_IDLE_TIMEOUT}
     * (5 seconds). A {@code null} or zero
     * value disables the wait.
     * The smallest considered unit is seconds (milliseconds are rounded up).
     */
    private Duration idleTimeout = DEFAULT_IDLE_TIMEOUT;

    /**
     * The longest a crawl thread may spend on one document: fetching it,
     * importing it, sending it (and documents found in it) to committers.
     * Past it, the crawler gives up on the document: it is recorded as an
     * error (firing {@code REJECTED_ERROR}), nothing more of it is sent to
     * committers, and the thread is interrupted, then replaced by a new one
     * if it does not let go of the document within a minute (or
     * the document timeout, if shorter). Should a node
     * end up with as many such threads it could not free as it has crawl
     * threads, the crawl is stopped, to be resumed on the next start.
     * Defaults to {@link #DEFAULT_DOCUMENT_TIMEOUT} (1 hour), long enough
     * for very large documents. A {@code null} or zero value disables it.
     */
    private Duration documentTimeout = DEFAULT_DOCUMENT_TIMEOUT;

    /**
     * Minimum amount of time to wait between each logging of crawling
     * progress. Minimum value is 1 second.
     * Defaults to {@link #DEFAULT_MIN_PROGRESS_LOGGING_INTERVAL}
     * (30 seconds).
     * A {@code null} value or a value below 1 second disables progress
     * logging.
     */
    private Duration minProgressLoggingInterval =
            DEFAULT_MIN_PROGRESS_LOGGING_INTERVAL;

    /**
     * <p>The strategy to adopt when there are orphans.  Orphans are
     * references that were processed in a previous run, but were not in the
     * current run.  In other words, they are leftovers from a previous run
     * that were not re-encountered in the current.
     * </p><p>
     * Unless explicitly stated otherwise by a crawler implementation, the
     * default strategy is to <code>PROCESS</code> orphans.
     * Setting a {@code null} value is the same as setting
     * <code>IGNORE</code>.
     * </p><p>
     * <b>Be careful:</b> Setting the orphan strategy to <code>DELETE</code>
     * is NOT recommended in most cases. There are times when a temporary
     * failure such as a network outage or a web page timing out, may cause
     * some documents not to be crawled. When this happens, unreachable
     * documents would be considered "orphans" and be deleted while under
     * normal circumstances, they should be kept.  Re-processing them
     * (default), is usually the safest approach to confirm they still
     * exist before deleting or updating them.
     * </p><p>
     * Orphans are only dealt with once a crawl session has fully completed:
     * not when a run ends early, because it reached {@link #maxDocuments},
     * {@link #maxCrawlDuration}, was stopped, or did not queue all of its
     * start references. Such a run is resumed by the next one, and orphans
     * are dealt with when the session completes.
     * </p><p>
     * To guard against a mass deletion, consider setting
     * {@link #maxDeletions} or {@link #maxDeletionsPercent}.
     * </p>
     */
    private OrphansStrategy orphansStrategy = OrphansStrategy.PROCESS;

    /**
     * <p>
     * The most deletion requests the crawler may send to committers in
     * one crawl session, for any reason: orphans, spoiled references
     * (e.g., not found), rejected documents, and what they contained.
     * A crawl session lasts from the start of a crawl to its completion,
     * however many runs it took (e.g., resumed after reaching
     * {@link #maxDocuments}), so splitting a session in several runs does
     * not get around it.
     * </p>
     * <p>
     * When the next deletion would exceed it, that deletion is not sent and
     * the crawler stops, logging an error and firing a
     * {@code CRAWLER_DELETION_LIMIT_REACHED} event. When orphans to be
     * deleted would exceed it on their own, none of them are deleted.
     * A stopped crawl session is resumed by the next run, which stops again
     * for as long as the limit is exceeded: once you confirmed the
     * deletions are legitimate, raise the limit and run the crawler again.
     * </p>
     * <p>
     * Default is -1 (unlimited).
     * </p>
     */
    private long maxDeletions = -1;

    /**
     * <p>
     * Same as {@link #maxDeletions}, but as a percentage (0 to 100) of the
     * references the crawler knew about when the crawl session began
     * (i.e., processed by the previous crawl session). For instance, 10
     * means no more than 10% of the documents processed last time may be
     * deleted in this crawl session. Has no effect when there is no
     * previous crawl session to compare with (e.g., the first one ever).
     * When both are set, the first limit reached stops the crawler.
     * </p>
     * <p>
     * Default is -1 (unlimited).
     * </p>
     */
    private double maxDeletionsPercent = -1;

    /**
     * <p>
     * Whether to stop the crawler when one of the configured
     * {@link #startReferences} cannot be read: it is not found, or answers
     * with a bad status or an error (e.g., a web site home page that is down,
     * or a file system root folder that is no longer mounted). Without
     * anything to discover documents from, every document below it would
     * otherwise be treated as gone, and possibly deleted (as a "not found"
     * spoiled reference, or as an orphan). A start reference that is
     * rejected by a filter does not stop the crawler.
     * </p>
     * <p>
     * When it happens, the crawler logs an error, fires a
     * {@code CRAWLER_START_REFERENCE_FAILED} event and stops. Nothing
     * is deleted. The next run resumes the crawl session, trying that start
     * reference again. Only applies to references from the
     * {@link #startReferences} list, not from files, providers or sitemaps.
     * </p>
     * <p>
     * Default is {@code false}.
     * </p>
     */
    private boolean stopOnStartReferenceFailure;

    /**
     * Change discovery strategy. Defaults to crawler-driven inventory scan.
     */
    private ChangeDiscovery changeDiscovery = ChangeDiscovery.CRAWLER_SCAN;

    private final List<Class<? extends Exception>> stopOnExceptions =
            new ArrayList<>();

    private final List<ReferenceFilter> referenceFilters = new ArrayList<>();
    private final List<MetadataFilter> metadataFilters = new ArrayList<>();
    private final List<DocumentFilter> documentFilters = new ArrayList<>();
    private final List<DocumentConsumer> preImportConsumers =
            new ArrayList<>();
    private final List<DocumentConsumer> postImportConsumers =
            new ArrayList<>();

    /**
     * The metadata checksummer.
     * Metadata checksum generation is disabled when {@code null}.
     */
    private MetadataChecksummer metadataChecksummer;

    /**
     * The Importer module configuration.
     */
    @JsonProperty("importer")
    private ImporterConfig importerConfig = new ImporterConfig();

    @JsonProperty("committers")
    @JacksonXmlElementWrapper(localName = "committers")
    @JacksonXmlProperty(localName = "committer")
    private final List<Committer> committers = new ArrayList<>();

    /**
     * Whether to turn ON deduplication based on metadata checksum.
     * To enable, {@link #getMetadataChecksummer()} must not return
     * {@code null}.
     * Not recommended unless you know for sure your metadata
     * checksum is acceptably unique.
     */
    private boolean metadataDeduplicate;

    /**
     * Whether to turn ON deduplication based on document checksum.
     * To enable, {@link #getDocumentChecksummer()} must not return
     * {@code null}.
     * Not recommended unless you know for sure your document
     * checksum is acceptably unique.
     */
    private boolean documentDeduplicate;

    /**
     * The document checksummer. Document checksum generation is disabled
     * when {@code null}.
     */
    private DocumentChecksummer documentChecksummer =
            new Md5DocumentChecksummer();

    /**
     * The spoiled state strategy resolver. A spoiled document is one that
     * was crawled properly before but on a subsequent crawl, it can no longer
     * be crawled for whatever reason (not found, bad status, server error,
     * etc.). When a whole source fails that way (e.g., during an outage),
     * deleting spoiled documents can delete many at once: consider setting
     * {@link #maxDeletions} or {@link #maxDeletionsPercent}.
     */
    private SpoiledReferenceStrategizer spoiledReferenceStrategizer =
            new GenericSpoiledReferenceStrategizer();

    private final List<EventListener<?>> eventListeners = new ArrayList<>();

    private FetchDirectiveSupport metadataFetchSupport =
            FetchDirectiveSupport.DISABLED;
    private FetchDirectiveSupport documentFetchSupport =
            FetchDirectiveSupport.REQUIRED;

    /**
     * One or more fetchers responsible for obtaining documents and their
     * metadata from a source.
     */
    private final List<Fetcher> fetchers = new ArrayList<>();

    /**
     * The maximum number of times a fetcher will re-attempt fetching
     * a resource in case of failures.  Default is zero (won't retry).
     */
    private int fetchersMaxRetries;

    /**
     * How long to wait before a failing fetcher re-attempts fetching
     * a resource in case of failures (in milliseconds).
     * Default is zero (no delay).
     */
    private Duration fetchersRetryDelay;

    //--- List Accessors -------------------------------------------------------

    /**
     * Gets the references to initiate crawling from.
     * @return start references (never {@code null})
     */
    public List<String> getStartReferences() {
        return Collections.unmodifiableList(startReferences);
    }

    /**
     * Sets the references to initiate crawling from.
     * @param startReferences start references
     * @return this
     */
    public CrawlerConfig setStartReferences(List<String> startReferences) {
        CollectionUtil.setAll(this.startReferences, startReferences);
        return this;
    }

    /**
     * Gets the file paths of seed files containing references to be used as
     * start references.  Files are expected to have one reference per line.
     * Blank lines and lines starting with # (comment) are ignored.
     * @return file paths of seed files containing references
     *         (never {@code null})
     */
    public List<Path> getStartReferencesFiles() {
        return Collections.unmodifiableList(startReferencesFiles);
    }

    /**
     * Sets the file paths of seed files containing references to be used as
     * start references.  Files are expected to have one reference per line.
     * Blank lines and lines starting with # (comment) are ignored.
     * @param startReferencesFiles file paths of seed files containing
     *     references
     * @return this
     */
    public CrawlerConfig setStartReferencesFiles(
            List<Path> startReferencesFiles) {
        CollectionUtil.setAll(this.startReferencesFiles, startReferencesFiles);
        return this;
    }

    /**
     * Gets the providers of references used as starting points for crawling.
     * Use this approach when references need to be provided
     * dynamically at launch time.
     * @return start references providers (never {@code null})
     */
    public List<ReferencesProvider> getStartReferencesProviders() {
        return Collections.unmodifiableList(startReferencesProviders);
    }

    /**
     * Sets the providers of references used as starting points for crawling.
     * Use this approach when references need to be provided
     * dynamically at launch time.
     * @param startReferencesProviders start references provider
     * @return this
     */
    public CrawlerConfig setStartReferencesProviders(
            List<ReferencesProvider> startReferencesProviders) {
        CollectionUtil.setAll(
                this.startReferencesProviders, startReferencesProviders);
        CollectionUtil.removeNulls(this.startReferencesProviders);
        return this;
    }

    /**
     * The exceptions we want to stop the crawler on.
     * By default the crawler will log exceptions from processing
     * a document and try to move on to the next without stopping.
     * Even if no exceptions are returned by this method,
     * the crawler can sometimes stop regardless if it cannot recover
     * safely from an exception.
     * To capture more exceptions, use a parent class (e.g., Exception
     * should catch them all).
     * @return exceptions that will stop the crawler when encountered
     */
    public List<Class<? extends Exception>> getStopOnExceptions() {
        return Collections.unmodifiableList(stopOnExceptions);
    }

    /**
     * Sets the exceptions we want to stop the crawler on.
     * By default the crawler will log exceptions from processing
     * a document and try to move on to the next without stopping.
     * Even if no exceptions are returned by this method,
     * the crawler can sometimes stop regardless if it cannot recover
     * safely from an exception.
     * To capture more exceptions, use a parent class (e.g., Exception
     * should catch them all).
     * @param stopOnExceptions exceptions that will stop the crawler when
     *         encountered
     * @return this
     */
    public CrawlerConfig setStopOnExceptions(
            List<Class<? extends Exception>> stopOnExceptions) {
        CollectionUtil.setAll(this.stopOnExceptions, stopOnExceptions);
        return this;
    }

    /**
     * Gets reference filters
     * @return reference filters
     */
    public List<ReferenceFilter> getReferenceFilters() {
        return Collections.unmodifiableList(referenceFilters);
    }

    /**
     * Sets reference filters.
     * @param referenceFilters the referenceFilters to set
     * @return this
     */
    public CrawlerConfig setReferenceFilters(
            List<ReferenceFilter> referenceFilters) {
        CollectionUtil.setAll(this.referenceFilters, referenceFilters);
        return this;
    }

    /**
     * Gets the document filters.
     * @return document filters
     */
    public List<DocumentFilter> getDocumentFilters() {
        return Collections.unmodifiableList(documentFilters);
    }

    /**
     * Sets document filters.
     * @param documentFilters document filters
     * @return this
     */
    public CrawlerConfig setDocumentFilters(
            List<DocumentFilter> documentFilters) {
        CollectionUtil.setAll(this.documentFilters, documentFilters);
        return this;
    }

    /**
     * Gets metadata filters.
     * @return metadata filters
     */
    public List<MetadataFilter> getMetadataFilters() {
        return Collections.unmodifiableList(metadataFilters);
    }

    /**
     * Sets metadata filters.
     * @param metadataFilters metadata filters
     * @return this
     */
    public CrawlerConfig setMetadataFilters(
            List<MetadataFilter> metadataFilters) {
        CollectionUtil.setAll(this.metadataFilters, metadataFilters);
        return this;
    }

    /**
     * Gets Committers responsible for persisting information
     * to a target location/repository.
     * @return list of Committers (never {@code null})
     */
    public List<Committer> getCommitters() {
        return Collections.unmodifiableList(committers);
    }

    /**
     * Sets Committers responsible for persisting information
     * to a target location/repository.
     * @param committers list of Committers
     * @return this
     */
    public CrawlerConfig setCommitters(List<Committer> committers) {
        CollectionUtil.setAll(this.committers, committers);
        return this;
    }

    /**
     * Adds a Committer responsible for persisting information
     * to a target location/repository.
     * @param committer a Committer
     * @return this
     */
    public CrawlerConfig addCommitter(Committer committer) {
        if (committer != null) {
            committers.add(committer);
        }
        return this;
    }

    /**
     * Gets event listeners.
     * Those are considered additions to automatically
     * detected configuration objects implementing {@link EventListener}.
     * @return event listeners.
     */
    public List<EventListener<?>> getEventListeners() {
        return Collections.unmodifiableList(eventListeners);
    }

    /**
     * Sets event listeners.
     * Those are considered additions to automatically
     * detected configuration objects implementing {@link EventListener}.
     * @param eventListeners event listeners.
     * @return this
     */
    public CrawlerConfig setEventListeners(
            List<EventListener<?>> eventListeners) {
        CollectionUtil.setAll(this.eventListeners, eventListeners);
        return this;
    }

    /**
     * Adds event listeners.
     * Those are considered additions to automatically
     * detected configuration objects implementing {@link EventListener}.
     * @param eventListeners event listeners.
     * @return this
     */
    public CrawlerConfig addEventListeners(
            List<EventListener<?>> eventListeners) {
        this.eventListeners.addAll(eventListeners);
        return this;
    }

    /**
     * Adds an event listener.
     * Those are considered additions to automatically
     * detected configuration objects implementing {@link EventListener}.
     * @param eventListener event listener.
     * @return this
     */
    public CrawlerConfig addEventListener(EventListener<?> eventListener) {
        eventListeners.add(eventListener);
        return this;
    }

    /**
     * Removes a single event listener from the list of registered listeners
     * if present.
     * @param eventListener event listener
     * @return <code>true</code> if the entity listener existed
     */
    public boolean removeEventListener(EventListener<?> eventListener) {
        return eventListeners.remove(eventListener);
    }

    /**
     * Clears all event listeners. The automatically
     * detected configuration objects implementing {@link EventListener}
     * are not cleared.
     * @return this
     */
    public CrawlerConfig clearEventListeners() {
        eventListeners.clear();
        return this;
    }

    /**
     * Gets pre-import consumers.
     * @return pre-import consumers
     */
    public List<DocumentConsumer> getPreImportConsumers() {
        return Collections.unmodifiableList(preImportConsumers);
    }

    /**
     * Sets pre-import consumers.
     * @param preImportConsumers pre-import consumers
     * @return this
     */
    public CrawlerConfig setPreImportConsumers(
            List<DocumentConsumer> preImportConsumers) {
        CollectionUtil.setAll(this.preImportConsumers, preImportConsumers);
        CollectionUtil.removeNulls(this.preImportConsumers);
        return this;
    }

    /**
     * Gets post-import consumers.
     * @return post-import consumers
     */
    public List<DocumentConsumer> getPostImportConsumers() {
        return Collections.unmodifiableList(postImportConsumers);
    }

    /**
     * Sets post-import consumers.
     * @param postImportConsumers post-import consumers
     * @return this
     */
    public CrawlerConfig setPostImportConsumers(
            List<DocumentConsumer> postImportConsumers) {
        CollectionUtil.setAll(this.postImportConsumers, postImportConsumers);
        CollectionUtil.removeNulls(this.postImportConsumers);
        return this;
    }

    /**
     * One or more fetchers responsible for pulling documents and document
     * metadata associated with a reference from a source.
     * When more than one are configured and for each documents, fetchers will
     * be invoked in their defined order, until the first one that accepts and
     * successfully process a reference (others are not invoked).
     * @return one or more fetchers
     */
    public List<Fetcher> getFetchers() { //NOSONAR
        return Collections.unmodifiableList(fetchers);
    }

    /**
     * One or more fetchers responsible for pulling documents and document
     * metadata associated with a reference from a source.
     * When more than one are configured and for each documents, fetchers will
     * be invoked in their defined order, until the first one that accepts and
     * successfully process a reference (others are not invoked).
     * @param fetchers one or more fetchers
     * @return this
     */
    public CrawlerConfig setFetchers(List<Fetcher> fetchers) {
        CollectionUtil.setAll((Collection<Fetcher>) this.fetchers, fetchers);
        return this;
    }
}

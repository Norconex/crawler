/* Copyright 2026 Norconex Inc.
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
package com.norconex.crawler.core.cmd.crawl.pipeline.orphans;

import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.core.session.CrawlerState;

import lombok.extern.slf4j.Slf4j;

/**
 * Decides whether orphans may be dealt with.
 * <p>
 * An orphan is a reference the previous crawl session knew about and this one
 * never encountered. That is only evidence it is gone once this crawl session
 * looked everywhere: when it is complete. A run that ended early did not, and
 * everything it had not reached yet would otherwise be taken for orphans.
 * The next run resumes the crawl session, and orphans are dealt with when it
 * completes.
 * </p>
 * <p>
 * Erring this way is deliberate. Skipping a legitimate orphan sweep costs a
 * stale document until the crawl session completes; the reverse deletes live
 * documents from the target repository.
 * </p>
 */
@Slf4j
final class OrphanSweepGuard {

    private OrphanSweepGuard() {
    }

    /**
     * Whether this run completed its crawl session, so orphans may be dealt
     * with. Logs why not when it did not.
     * @param session the crawl session
     * @return {@code true} if orphans may be dealt with
     */
    static boolean canSweep(CrawlerSession session) {
        // Reaching maxDocuments or maxCrawlDuration ends the crawl step
        // normally, but marks the run as stopped (paused).
        if (session.isStopRequested()
                || session.getCrawlState() == CrawlerState.STOPPED) {
            LOG.info("""
                    Crawl run stopped before completing its crawl session \
                    (e.g., max documents, max duration, or a stop request): \
                    orphans are not dealt with. They will be once a run \
                    completes the crawl session.""");
            return false;
        }

        // References still queued mean the crawl did not visit them, so their
        // absence proves nothing.
        var ledger = session.getCrawlContext().getCrawlEntryLedger();
        if (!ledger.isQueuedEntryEmpty()) {
            LOG.warn("""
                    Crawl ended with {} reference(s) still queued, so orphans \
                    are not dealt with: references not visited cannot be \
                    assumed gone. Run the crawler again to complete the \
                    crawl session.""",
                    ledger.getQueuedEntryCount());
            return false;
        }

        // A start reference never queued means everything reached from it
        // was never looked for.
        if (!session.isStartRefsAllQueued()) {
            LOG.warn("""
                    Not all start references were queued in this crawl \
                    session (e.g., queueing them failed), so orphans are not \
                    dealt with: references they lead to were not looked \
                    for. Run the crawler again to complete the crawl \
                    session.""");
            return false;
        }
        return true;
    }
}

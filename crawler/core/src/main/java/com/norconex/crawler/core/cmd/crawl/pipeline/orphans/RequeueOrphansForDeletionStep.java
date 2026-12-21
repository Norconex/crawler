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
package com.norconex.crawler.core.cmd.crawl.pipeline.orphans;

import org.apache.commons.lang3.mutable.MutableLong;

import com.norconex.crawler.core.cluster.pipeline.BaseStep;
import com.norconex.crawler.core.cmd.crawl.DeletionGuard;
import com.norconex.crawler.core.cmd.crawl.pipeline.process.CrawlerProcessStep;
import com.norconex.crawler.core.cmd.crawl.pipeline.process.ProcessChildren;
import com.norconex.crawler.core.session.CrawlerSession;

import lombok.extern.slf4j.Slf4j;

/**
 * Queue orphans for deletion.
 * <p>
 * Only once the crawl session is complete (see {@link OrphanSweepGuard}), and
 * only if deleting them all stays within the deletion limits (see
 * {@link DeletionGuard}). Only entries queued here, flagged as deleted, are
 * deleted by the step that follows.
 * </p>
 */
@Slf4j
public class RequeueOrphansForDeletionStep extends BaseStep {

    public RequeueOrphansForDeletionStep(String id) {
        super(id);
    }

    @Override
    public void execute(CrawlerSession session) {
        var ctx = session.getCrawlContext();

        var orphanCount = ctx.getCrawlEntryLedger().getBaselineCount();
        if (orphanCount == 0) {
            LOG.info("There are no orphans to process.");
            return;
        }

        if (!OrphanSweepGuard.canSweep(session)) {
            return;
        }

        // All or nothing: better than deleting up to the limit and stopping
        // halfway through.
        if (!DeletionGuard.checkPlanned(session, orphanCount,
                "up to %s orphan reference(s)".formatted(orphanCount))) {
            return;
        }

        LOG.info("Queueing orphan references for deletion...");

        var count = new MutableLong();
        ctx.getCrawlEntryLedger().forEachBaseline(entry -> {
            // What was split off from a document goes when its parent does,
            // so it is not asked for twice.
            if (ProcessChildren.hasKnownParent(session, entry)) {
                return;
            }
            entry.setDeleted(true);
            ctx.getCrawlEntryLedger().queue(entry);
            count.increment();
        });
        session.getCrawlRunAttributes().setInteger(
                CrawlerProcessStep.ATTR_ORPHANS_QUEUED_FOR_DELETION,
                (int) Math.min(Integer.MAX_VALUE, count.longValue()));
        LOG.info("{} orphan references queued for deletion.", count);
    }
}

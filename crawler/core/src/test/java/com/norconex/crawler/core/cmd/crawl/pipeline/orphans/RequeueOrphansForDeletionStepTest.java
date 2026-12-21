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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.cluster.impl.memory.InMemoryCacheMap;
import com.norconex.crawler.core.cmd.crawl.pipeline.process.CrawlerProcessStep;
import com.norconex.crawler.core.context.CrawlerContext;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.ledger.CrawlerEntry;
import com.norconex.crawler.core.ledger.CrawlerEntryLedger;
import com.norconex.crawler.core.session.CrawlerAttributes;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.core.session.CrawlerState;

/**
 * Tests for {@link RequeueOrphansForDeletionStep}.
 */
@Timeout(30)
@SuppressWarnings("null")
class RequeueOrphansForDeletionStepTest {

    private final CrawlerConfig config = new CrawlerConfig();
    private final CrawlerAttributes runAttributes =
            new CrawlerAttributes(new InMemoryCacheMap<>("run"));

    // A crawl session that completed: everything queued was visited.
    private CrawlerSession buildSession(CrawlerEntryLedger ledger) {
        var session = mock(CrawlerSession.class);
        var crawlContext = mock(CrawlerContext.class);
        when(session.getCrawlContext()).thenReturn(crawlContext);
        when(crawlContext.getCrawlEntryLedger()).thenReturn(ledger);
        when(crawlContext.getCrawlConfig()).thenReturn(config);
        when(session.getCrawlState()).thenReturn(CrawlerState.RUNNING);
        when(session.isStartRefsAllQueued()).thenReturn(true);
        when(session.getSessionAttributes()).thenReturn(
                new CrawlerAttributes(new InMemoryCacheMap<>("session")));
        when(session.getCrawlRunAttributes()).thenReturn(runAttributes);
        when(ledger.isQueuedEntryEmpty()).thenReturn(true);
        return session;
    }

    private CrawlerEntryLedger ledgerWithOrphans(String... refs) {
        var ledger = mock(CrawlerEntryLedger.class);
        when(ledger.getBaselineCount()).thenReturn((long) refs.length);
        doAnswer(inv -> {
            Consumer<CrawlerEntry> consumer = inv.getArgument(0);
            for (String ref : refs) {
                consumer.accept(new CrawlerEntry(ref));
            }
            return null;
        }).when(ledger).forEachBaseline(any());
        return ledger;
    }

    private int queuedForDeletion() {
        return runAttributes.getInteger(
                CrawlerProcessStep.ATTR_ORPHANS_QUEUED_FOR_DELETION);
    }

    @Test
    void noOrphans_doesNotQueueAnything() {
        var ledger = mock(CrawlerEntryLedger.class);
        when(ledger.getBaselineCount()).thenReturn(0L);

        new RequeueOrphansForDeletionStep("step-id")
                .execute(buildSession(ledger));

        verify(ledger, never()).queue(any());
    }

    @Test
    void crawlEndedEarly_doesNotDeleteAnything() {
        // References still queued mean the crawl never looked at them, so
        // their absence from this run proves nothing. This is what a crawl
        // that hit maxDocuments or maxCrawlDuration looks like, and without
        // the guard every reference it had not reached yet was deleted from
        // the target as an orphan.
        var ledger = mock(CrawlerEntryLedger.class);
        when(ledger.getBaselineCount()).thenReturn(5L);
        when(ledger.getQueuedEntryCount()).thenReturn(1_000L);

        var session = buildSession(ledger);
        when(ledger.isQueuedEntryEmpty()).thenReturn(false);
        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, never()).queue(any());
        verify(ledger, never()).forEachBaseline(any());
        assertThat(queuedForDeletion()).isZero();
    }

    @Test
    void runStoppedAtMaxDocuments_doesNotDeleteAnything() {
        // Issue #1373. Max documents (or max duration) reached marks the run
        // as stopped (paused), to be resumed by the next one.
        var ledger = ledgerWithOrphans("ref-a", "ref-b");
        var session = buildSession(ledger);
        when(session.getCrawlState()).thenReturn(CrawlerState.STOPPED);

        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, never()).queue(any());
        assertThat(queuedForDeletion()).isZero();
    }

    @Test
    void stopRequested_doesNotDeleteAnything() {
        var ledger = ledgerWithOrphans("ref-a");
        var session = buildSession(ledger);
        when(session.isStopRequested()).thenReturn(true);

        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, never()).queue(any());
    }

    @Test
    void startReferencesNotAllQueued_doesNotDeleteAnything() {
        // E.g., queueing them in the background failed: what they lead to
        // was never looked for.
        var ledger = ledgerWithOrphans("ref-a");
        var session = buildSession(ledger);
        when(session.isStartRefsAllQueued()).thenReturn(false);

        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, never()).queue(any());
    }

    @Test
    void orphansOverTheDeletionLimit_noneQueued_andCrawlerStopped() {
        config.setMaxDeletions(2);
        var ledger = ledgerWithOrphans("ref-a", "ref-b", "ref-c");
        var session = buildSession(ledger);

        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, never()).queue(any());
        verify(session).requestStop();
        verify(session).fire(argThat((CrawlerEvent e) -> e.is(
                CrawlerEvent.CRAWLER_DELETION_LIMIT_REACHED)));
        assertThat(queuedForDeletion()).isZero();
    }

    @Test
    void orphansWithinTheDeletionLimit_allQueued() {
        config.setMaxDeletions(3);
        var ledger = ledgerWithOrphans("ref-a", "ref-b", "ref-c");
        var session = buildSession(ledger);

        new RequeueOrphansForDeletionStep("step-id").execute(session);

        verify(ledger, times(3)).queue(any());
        verify(session, never()).requestStop();
        assertThat(queuedForDeletion()).isEqualTo(3);
    }

    @Test
    void completedCrawlWithOrphans_queuesAllForDeletion() {
        var ledger = mock(CrawlerEntryLedger.class);
        var entry1 = new CrawlerEntry("ref-a");
        var entry2 = new CrawlerEntry("ref-b");
        var queued = new ArrayList<CrawlerEntry>();

        when(ledger.getBaselineCount()).thenReturn(2L);
        doAnswer(inv -> {
            Consumer<CrawlerEntry> consumer = inv.getArgument(0);
            consumer.accept(entry1);
            consumer.accept(entry2);
            return null;
        }).when(ledger).forEachBaseline(any());
        doAnswer(inv -> {
            queued.add(inv.getArgument(0));
            return null;
        }).when(ledger).queue(any());

        new RequeueOrphansForDeletionStep("step-id")
                .execute(buildSession(ledger));

        verify(ledger, times(2)).queue(any());
        assertThat(queued).allMatch(CrawlerEntry::isDeleted);
        assertThat(queued).extracting(CrawlerEntry::getReference)
                .containsExactlyInAnyOrder("ref-a", "ref-b");
        assertThat(queuedForDeletion()).isEqualTo(2);
    }
}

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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.committer.core.service.CommitterService;
import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.cluster.impl.memory.InMemoryCacheMap;
import com.norconex.crawler.core.cmd.crawl.DeletionGuard;
import com.norconex.crawler.core.cmd.crawl.DeletionLimitException;
import com.norconex.crawler.core.context.CrawlerContext;
import com.norconex.crawler.core.doc.CrawlerDocContext;
import com.norconex.crawler.core.ledger.CrawlerEntry;
import com.norconex.crawler.core.ledger.CrawlerEntryLedger;
import com.norconex.crawler.core.ledger.ProcessingOutcome;
import com.norconex.crawler.core.session.CrawlerAttributes;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.importer.doc.Doc;

/**
 * Tests for {@link ProcessDelete}.
 */
@Timeout(30)
class ProcessDeleteTest {

    private final CrawlerConfig config = new CrawlerConfig();
    private final CrawlerAttributes sessionAttributes =
            new CrawlerAttributes(new InMemoryCacheMap<>("session"));

    private ProcessContext buildCtx(String ref) {
        var entry = new CrawlerEntry(ref);
        var doc = new Doc(ref);
        var docContext = CrawlerDocContext.builder()
                .doc(doc)
                .currentCrawlEntry(entry)
                .build();

        var committerService = mock(CommitterService.class);
        var crawlContext = mock(CrawlerContext.class);
        var session = mock(CrawlerSession.class);
        when(session.getCrawlContext()).thenReturn(crawlContext);
        when(session.getCrawlSessionId()).thenReturn("cs-test");
        when(crawlContext.getCommitterService()).thenReturn(committerService);
        when(crawlContext.getCrawlConfig()).thenReturn(config);
        when(session.getSessionAttributes()).thenReturn(sessionAttributes);
        when(session.getCrawlRunAttributes()).thenReturn(
                new CrawlerAttributes(new InMemoryCacheMap<>("run")));

        return new ProcessContext()
                .crawlSession(session)
                .docContext(docContext)
                .finalized(true); // prevents ProcessFinalize from executing
    }

    @Test
    void execute_setsDeletedOutcome() {
        var ctx = buildCtx("http://example.com/deleted");

        ProcessDelete.execute(ctx);

        assertThat(ctx.docContext().getCurrentCrawlEntry()
                .getProcessingOutcome()).isEqualTo(ProcessingOutcome.DELETED);
    }

    @Test
    void execute_callsCommitterServiceDelete() {
        var ctx = buildCtx("http://example.com/deleted");
        var committerService =
                ctx.crawlSession()
                        .getCrawlContext().getCommitterService();

        ProcessDelete.execute(ctx);

        verify(committerService).delete(any(Doc.class));
    }

    @Test
    void execute_callsDeleteWithCorrectDoc() {
        var ctx = buildCtx("http://example.com/my-doc");

        ProcessDelete.execute(ctx);

        assertThat(ctx.docContext().getDoc().getReference())
                .isEqualTo("http://example.com/my-doc");
    }

    @Test
    void deletionsUpToTheLimitAreSent_theNextOneStopsTheCrawler() {
        config.setMaxDeletions(2);
        var first = buildCtx("http://example.com/1");
        var second = buildCtx("http://example.com/2");
        var third = buildCtx("http://example.com/3");

        ProcessDelete.execute(first);
        ProcessDelete.execute(second);
        assertThatExceptionOfType(DeletionLimitException.class)
                .isThrownBy(() -> ProcessDelete.execute(third));

        verify(first.crawlSession().getCrawlContext().getCommitterService())
                .delete(any(Doc.class));
        verify(second.crawlSession().getCrawlContext().getCommitterService())
                .delete(any(Doc.class));
        verify(third.crawlSession().getCrawlContext().getCommitterService(),
                never()).delete(any(Doc.class));
        verify(third.crawlSession()).requestStop();
        assertThat(DeletionGuard.getDeletionCount(third.crawlSession()))
                .isEqualTo(2);
    }

    @Test
    void percentLimitIsMeasuredAgainstTheBaselineAtSessionStart() {
        // 10% of 20 references known when the crawl session began.
        config.setMaxDeletionsPercent(10);
        var ctx = buildCtx("http://example.com/1");
        var ledger = mock(CrawlerEntryLedger.class);
        when(ledger.getBaselineCount()).thenReturn(20L);
        when(ctx.crawlSession().getCrawlContext().getCrawlEntryLedger())
                .thenReturn(ledger);
        DeletionGuard.init(ctx.crawlSession());
        // Taken once per crawl session: what is processed afterwards no
        // longer changes it.
        when(ledger.getBaselineCount()).thenReturn(3L);
        DeletionGuard.init(ctx.crawlSession());

        assertThat(DeletionGuard.getLimit(ctx.crawlSession())).isEqualTo(2);

        // The lowest limit wins.
        config.setMaxDeletions(1);
        assertThat(DeletionGuard.getLimit(ctx.crawlSession())).isEqualTo(1);
    }

    @Test
    void deletionsAreCountedPerCrawlSession() {
        // Session attributes outlive crawl sessions: a new one starts at zero.
        config.setMaxDeletions(1);
        var ctx = buildCtx("http://example.com/1");
        var session = ctx.crawlSession();
        when(session.getCrawlContext().getCrawlEntryLedger())
                .thenReturn(mock(CrawlerEntryLedger.class));
        DeletionGuard.init(session);
        ProcessDelete.execute(ctx);
        assertThat(DeletionGuard.getDeletionCount(session)).isEqualTo(1);

        when(session.getCrawlSessionId()).thenReturn("cs-next");
        DeletionGuard.init(session);
        assertThat(DeletionGuard.getDeletionCount(session)).isZero();
        assertThat(sessionAttributes.getCache().keys())
                .noneMatch(k -> k.endsWith("@cs-test"));
    }

    @Test
    void noLimit_nothingIsCounted() {
        var ctx = buildCtx("http://example.com/1");

        ProcessDelete.execute(ctx);

        assertThat(DeletionGuard.getLimit(ctx.crawlSession())).isEqualTo(-1);
        assertThat(DeletionGuard.getDeletionCount(ctx.crawlSession()))
                .isZero();
    }
}

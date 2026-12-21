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
package com.norconex.crawler.core.cmd.crawl.pipeline.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.cmd.crawl.pipeline.process.CrawlerProcessStep.ProcessQueueAction;
import com.norconex.crawler.core.context.CrawlerContext;
import com.norconex.crawler.core.session.CrawlerAttributes;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.core.util.ScopedThreadFactoryCreator;

/**
 * The orphan deletion step only processes the queue when orphans were
 * queued for deletion: otherwise what the queue holds is what a crawl left
 * unvisited, which must not be deleted.
 */
@Timeout(30)
class CrawlerProcessStepOrphansTest {

    @Test
    void deleteOrphans_noneQueued_queueNotProcessed() {
        assertThat(processQueueCalls(
                ProcessQueueAction.DELETE_ORPHANS, 0)).isZero();
    }

    @Test
    void deleteOrphans_someQueued_queueProcessed() {
        assertThat(processQueueCalls(
                ProcessQueueAction.DELETE_ORPHANS, 3)).isPositive();
    }

    @Test
    void crawlAll_queueProcessedRegardless() {
        assertThat(processQueueCalls(
                ProcessQueueAction.CRAWL_ALL, 0)).isPositive();
    }

    private static int processQueueCalls(
            ProcessQueueAction action, int orphansQueued) {
        var cfg = new CrawlerConfig().setNumThreads(1);
        var ctx = mock(CrawlerContext.class);
        when(ctx.getCrawlConfig()).thenReturn(cfg);
        when(ctx.getThreadFactoryCreator())
                .thenReturn(new ScopedThreadFactoryCreator("scope"));
        var runAttribs = mock(CrawlerAttributes.class);
        when(runAttribs.getInteger(
                CrawlerProcessStep.ATTR_ORPHANS_QUEUED_FOR_DELETION))
                        .thenReturn(orphansQueued);
        var session = mock(CrawlerSession.class);
        when(session.getCrawlContext()).thenReturn(ctx);
        when(session.getCrawlerId())
                .thenReturn("orphans-test-" + UUID.randomUUID());
        when(session.getCrawlRunAttributes()).thenReturn(runAttribs);

        var calls = new AtomicInteger();
        var step = new CrawlerProcessStep("process", action) {
            @Override
            void processQueue(CrawlerSession s, CrawlSlot slot) {
                calls.incrementAndGet();
            }
        };
        step.execute(session);
        return calls.get();
    }
}

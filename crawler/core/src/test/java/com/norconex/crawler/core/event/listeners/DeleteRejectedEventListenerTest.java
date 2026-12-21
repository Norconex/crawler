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
package com.norconex.crawler.core.event.listeners;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.norconex.committer.core.service.CommitterService;
import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.cluster.CacheManager;
import com.norconex.crawler.core.cluster.CacheMap;
import com.norconex.crawler.core.cluster.CacheSet;
import com.norconex.crawler.core.cluster.Cluster;
import com.norconex.crawler.core.context.CrawlerContext;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.ledger.CrawlerEntry;
import com.norconex.crawler.core.ledger.CrawlerEntryLedger;
import com.norconex.crawler.core.ledger.ProcessingOutcome;
import com.norconex.crawler.core.session.CrawlerAttributes;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.core.session.CrawlerState;

/**
 * Rejected references are deleted once the crawl session completes, in
 * whichever run that is, within the deletion limit.
 */
@Timeout(30)
class DeleteRejectedEventListenerTest {

    private CrawlerSession session;
    private CrawlerConfig crawlConfig;
    private CommitterService<?> committers;
    private CrawlerEntryLedger ledger;
    private DeleteRejectedEventListener listener;

    @BeforeEach
    void setUp() {
        crawlConfig = new CrawlerConfig();
        committers = mock(CommitterService.class);
        ledger = mock(CrawlerEntryLedger.class);
        var ctx = mock(CrawlerContext.class);
        when(ctx.getCrawlConfig()).thenReturn(crawlConfig);
        when(ctx.getCommitterService())
                .thenReturn((CommitterService) committers);
        when(ctx.getCrawlEntryLedger()).thenReturn(ledger);

        var cacheManager = mock(CacheManager.class);
        when(cacheManager.getCacheSet(anyString())).thenReturn(new SetCache());
        var cluster = mock(Cluster.class);
        when(cluster.getCacheManager()).thenReturn(cacheManager);

        session = mock(CrawlerSession.class);
        when(session.getCrawlContext()).thenReturn(ctx);
        when(session.getCluster()).thenReturn(cluster);
        when(session.getCrawlSessionId()).thenReturn("session-1");
        doAnswer(inv -> {
            inv.getArgument(1, Runnable.class).run();
            return null;
        }).when(session).oncePerSession(anyString(), any(Runnable.class));
        var sessionAttribs = mock(CrawlerAttributes.class);
        when(sessionAttribs.getCache()).thenReturn(mock(CacheMap.class));
        when(sessionAttribs.getString(anyString()))
                .thenReturn(Optional.empty());
        when(session.getSessionAttributes()).thenReturn(sessionAttribs);
        var runAttribs = mock(CrawlerAttributes.class);
        when(runAttribs.setStringIfAbsent(anyString(), anyString()))
                .thenReturn(true);
        when(session.getCrawlRunAttributes()).thenReturn(runAttribs);

        listener = new DeleteRejectedEventListener();
    }

    @Test
    void sessionNotComplete_deletionsLeftForLater() {
        crawl(CrawlerState.STOPPED, "ref-1", "ref-2");
        verify(committers, never()).delete(any());
    }

    @Test
    void sessionComplete_rejectionsDeleted() {
        crawl(CrawlerState.COMPLETED, "ref-1", "ref-2");
        verify(committers, times(2)).delete(any());
    }

    @Test
    void previouslyProcessedOnly_othersSkipped() {
        listener.getConfiguration().setPreviouslyProcessedOnly(true);
        var processed = new CrawlerEntry("ref-1");
        processed.setProcessingOutcome(ProcessingOutcome.NEW);
        when(ledger.getBaselineEntry("ref-1"))
                .thenReturn(Optional.of(processed));
        when(ledger.getBaselineEntry("ref-2")).thenReturn(Optional.empty());

        crawl(CrawlerState.COMPLETED, "ref-1", "ref-2");
        verify(committers, times(1)).delete(any());
    }

    @Test
    void deletionLimitReached_restNotDeleted() {
        crawlConfig.setMaxDeletions(0);
        crawl(CrawlerState.COMPLETED, "ref-1", "ref-2");
        verify(committers, never()).delete(any());
        // the crawl is over: nothing to stop
        verify(session, never()).requestStop();
    }

    private void crawl(CrawlerState endState, String... rejected) {
        when(session.getCrawlState()).thenReturn(endState);
        listener.accept(event(CrawlerEvent.CRAWLER_CRAWL_BEGIN, null));
        for (String ref : rejected) {
            listener.accept(event(CrawlerEvent.REJECTED_FILTER,
                    new CrawlerEntry(ref)));
        }
        listener.accept(event(CrawlerEvent.CRAWLER_CRAWL_END, null));
    }

    private CrawlerEvent event(String name, CrawlerEntry entry) {
        return CrawlerEvent.builder()
                .name(name)
                .source(session)
                .crawlSession(session)
                .crawlEntry(entry)
                .build();
    }

    private static class SetCache implements CacheSet {
        private final Set<String> set = new LinkedHashSet<>();

        @Override
        public boolean isEmpty() {
            return set.isEmpty();
        }

        @Override
        public void add(String key) {
            set.add(key);
        }

        @Override
        public void remove(String key) {
            set.remove(key);
        }

        @Override
        public void clear() {
            set.clear();
        }

        @Override
        public boolean contains(String key) {
            return set.contains(key);
        }

        @Override
        public Iterator<String> iterator() {
            return set.iterator();
        }

        @Override
        public long size() {
            return set.size();
        }

        @Override
        public void forEach(Consumer<String> action) {
            set.forEach(action);
        }
    }
}

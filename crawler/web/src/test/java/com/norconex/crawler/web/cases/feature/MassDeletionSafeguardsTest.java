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
package com.norconex.crawler.web.cases.feature;

import static com.norconex.crawler.web.mocks.MockWebsite.serverUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.MediaType.HTML_UTF_8;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Timeout;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.junit.jupiter.MockServerSettings;
import org.mockserver.model.MediaType;

import com.norconex.committer.core.DeleteRequest;
import com.norconex.commons.lang.event.Event;
import com.norconex.commons.lang.event.EventListener;
import com.norconex.crawler.core.CrawlerConfig.OrphansStrategy;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.web.WebCrawlerConfig;
import com.norconex.crawler.web.doc.operations.sitemap.impl.GenericSitemapResolver;
import com.norconex.crawler.web.event.WebCrawlerEvent;
import com.norconex.crawler.web.junit.WebCrawlingTest;
import com.norconex.crawler.web.junit.WebCrawlingTestCapturer;

/**
 * Safeguards against deleting documents that still exist, with the orphans
 * strategy set to {@code DELETE}: a crawl session that has not completed
 * deletes nothing (issue #1373), a start sitemap that cannot be read can stop
 * the crawler (discussion #1374), and deletions can be limited.
 */
@MockServerSettings
@Timeout(120) // several crawls: hang guard with room for loaded CI
class MassDeletionSafeguardsTest {

    private static final String SITEMAP_PATH = "/massDeletion/sitemap.xml";

    // Issue #1373: on reaching maxDocuments, every reference still queued was
    // deleted, the very first run included.
    @WebCrawlingTest
    void crawlSessionStoppingAtMaxDocuments_deletesNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        whenSite(client, 20);
        // Small batches, so what the crawl did not reach is left in the
        // shared queue, as it is with a site larger than a batch (the issue
        // had 28k URLs).
        config(client, cfg).setMaxDocuments(5).setMaxQueueBatchSize(2);

        // The crawl session takes 4 runs, each processing 5 documents.
        for (var run = 1; run <= 4; run++) {
            var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                    .getCommitter();
            assertThat(mem.getDeleteCount()).as("deletes on run " + run)
                    .isZero();
            assertThat(mem.getUpsertCount()).as("upserts on run " + run)
                    .isEqualTo(5);
        }

        // Reaching the maximum on the last document still leaves the crawl
        // session paused: one more run completes it, with nothing to do.
        cfg.setMaxDocuments(-1);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();

        // A new crawl session, where 3 pages are no longer listed: once it
        // completes, they are deleted, and nothing else.
        whenSite(client, 17);
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteRequests())
                .map(DeleteRequest::getReference)
                .containsExactlyInAnyOrderElementsOf(pageUrls(client, 17, 20));
    }

    // Discussion #1374, without the option: a start sitemap that cannot be
    // read once has all its documents deleted as orphans.
    @WebCrawlingTest
    void startSitemapFailing_withoutStopping_deletesItsDocuments(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        whenSite(client, 5);
        config(client, cfg);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        whenSitemapFails(client);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();

        assertThat(mem.getDeleteCount()).isEqualTo(5);
        assertThat(events).contains(WebCrawlerEvent.SITEMAP_RESOLVE_ERROR);
    }

    // Discussion #1374, with the option: the crawler stops, and the crawl
    // session resumes once the sitemap can be read again.
    @WebCrawlingTest
    void startSitemapFailing_stopsTheCrawler_andDeletesNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        whenSite(client, 5);
        var resolver = new GenericSitemapResolver();
        resolver.getConfiguration().setStopOnStartSitemapFailure(true);
        config(client, cfg).setSitemapResolver(resolver);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        whenSitemapFails(client);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events).contains(WebCrawlerEvent.SITEMAP_RESOLVE_ERROR);

        // The sitemap is back, without one page: the resumed crawl session
        // completes, and only that page is deleted.
        whenSite(client, 4);
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteRequests())
                .map(DeleteRequest::getReference)
                .containsExactlyInAnyOrderElementsOf(pageUrls(client, 4, 5));
    }

    @WebCrawlingTest
    void orphansOverTheDeletionLimit_noneDeleted_untilTheLimitIsRaised(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        whenSite(client, 10);
        config(client, cfg).setMaxDeletionsPercent(20);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        // Half the pages gone: more than 20% of the 10 known.
        whenSite(client, 5);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events)
                .contains(CrawlerEvent.CRAWLER_DELETION_LIMIT_REACHED);

        // Still exceeded on the run resuming the crawl session.
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();

        // Confirmed legitimate: the limit is raised, the session completes.
        cfg.setMaxDeletionsPercent(50);
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteRequests())
                .map(DeleteRequest::getReference)
                .containsExactlyInAnyOrderElementsOf(pageUrls(client, 5, 10));
    }

    //--- Helpers --------------------------------------------------------------

    private static WebCrawlerConfig config(
            ClientAndServer client, WebCrawlerConfig cfg) {
        cfg.setStartReferencesSitemaps(
                List.of(serverUrl(client, SITEMAP_PATH)))
                .setSitemapLocator(null)
                .setMaxDepth(0)
                .setOrphansStrategy(OrphansStrategy.DELETE);
        return cfg;
    }

    private static Queue<String> captureEvents(WebCrawlerConfig cfg) {
        Queue<String> names = new ConcurrentLinkedQueue<>();
        cfg.addEventListener(
                (EventListener<Event>) e -> names.add(e.getName()));
        return names;
    }

    private static List<String> pageUrls(
            ClientAndServer client, int fromIncl, int toExcl) {
        return IntStream.range(fromIncl, toExcl)
                .mapToObj(i -> serverUrl(client, pagePath(i)))
                .toList();
    }

    private static String pagePath(int i) {
        return "/massDeletion/page%02d.html".formatted(i);
    }

    // A sitemap listing the first pages, all pages always being there.
    private static void whenSite(ClientAndServer client, int listedPages) {
        client.reset();
        var urls = pageUrls(client, 0, listedPages).stream()
                .map("<url><loc>%s</loc></url>"::formatted)
                .collect(Collectors.joining("\n"));
        client.when(request(SITEMAP_PATH)).respond(response().withBody("""
                <?xml version="1.0" encoding="UTF-8"?>
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">
                %s
                </urlset>
                """.formatted(urls), MediaType.XML_UTF_8));
        whenPages(client);
    }

    private static void whenSitemapFails(ClientAndServer client) {
        client.reset();
        client.when(request(SITEMAP_PATH))
                .respond(response().withStatusCode(503));
        whenPages(client);
    }

    private static void whenPages(ClientAndServer client) {
        client.when(request().withPath("/massDeletion/page.*"))
                .respond(response().withBody("A page.", HTML_UTF_8));
    }
}

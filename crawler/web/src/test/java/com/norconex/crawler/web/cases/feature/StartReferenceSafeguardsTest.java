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

import org.junit.jupiter.api.Timeout;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.junit.jupiter.MockServerSettings;

import com.norconex.committer.core.DeleteRequest;
import com.norconex.commons.lang.event.Event;
import com.norconex.commons.lang.event.EventListener;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.web.WebCrawlerConfig;
import com.norconex.crawler.web.event.WebCrawlerEvent;
import com.norconex.crawler.web.junit.WebCrawlingTest;
import com.norconex.crawler.web.junit.WebCrawlingTestCapturer;

/**
 * A start reference that can no longer be read, or that now redirects (a
 * site moved to a new domain, a login no longer accepted), makes the
 * documents it led to look gone. Both can stop the crawler instead of having
 * them deleted.
 */
@MockServerSettings
@Timeout(120) // several crawls: hang guard with room for loaded CI
class StartReferenceSafeguardsTest {

    private static final String HOME = "/startRef/home.html";
    private static final String REAL_HOME = "/startRef/real-home.html";
    private static final String LOGIN = "/startRef/login.html";

    // Without the option, a login no longer accepted (every page now
    // redirecting to the login page) deletes everything.
    @WebCrawlingTest
    void everythingRedirectingToLogin_withoutStopping_deletesAll(
            ClientAndServer client, WebCrawlerConfig cfg) {
        config(client, cfg, HOME);
        whenSite(client);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        whenEverythingRedirectsToLogin(client);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isEqualTo(3);
    }

    @WebCrawlingTest
    void startReferenceNowRedirecting_stopsTheCrawler_deletingNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        config(client, cfg, HOME).setStopOnStartReferenceRedirectChange(true);
        whenSite(client);
        assertThat(WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter().getUpsertCount()).isEqualTo(3);
        assertThat(events).doesNotContain(
                WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED);

        whenEverythingRedirectsToLogin(client);
        // the same again on resume, for as long as it redirects
        for (var i = 0; i < 2; i++) {
            events.clear();
            var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                    .getCommitter();
            assertThat(mem.getDeleteCount()).isZero();
            assertThat(events).contains(
                    WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED);
        }

        // the login works again: the session resumes and completes
        whenSite(client);
        events.clear();
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events).doesNotContain(
                WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED);
    }

    // A start reference that always redirected to the same page (e.g., to
    // https or to a language home page) does not stop the crawler.
    @WebCrawlingTest
    void startReferenceRedirectingAsBefore_doesNotStopTheCrawler(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        config(client, cfg, HOME).setStopOnStartReferenceRedirectChange(true);
        whenHomeRedirectsTo(client, REAL_HOME);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        // The pages are crawled as usual. (The redirecting home page itself
        // gets one deletion request, as any reference that was not a
        // document in the previous crawl session.)
        assertThat(mem.getDeleteRequests())
                .map(DeleteRequest::getReference)
                .noneMatch(ref -> ref.contains("page"));
        assertThat(events).doesNotContain(
                WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED);

        // ...but redirecting somewhere else does
        whenHomeRedirectsTo(client, LOGIN);
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events).contains(
                WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED);
    }

    @WebCrawlingTest
    void startReferenceDown_stopsTheCrawler_deletingNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        var events = captureEvents(cfg);
        config(client, cfg, HOME).setStopOnStartReferenceFailure(true);
        whenSite(client);
        WebCrawlingTestCapturer.crawlAndCapture(cfg);

        client.reset();
        client.when(request(HOME)).respond(response().withStatusCode(503));
        whenPages(client);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events)
                .contains(CrawlerEvent.CRAWLER_START_REFERENCE_FAILED);
    }

    //--- Helpers --------------------------------------------------------------

    private static WebCrawlerConfig config(
            ClientAndServer client, WebCrawlerConfig cfg, String startPath) {
        cfg.setSitemapLocator(null)
                .setStartReferences(List.of(serverUrl(client, startPath)))
                .setMaxDepth(1);
        return cfg;
    }

    private static Queue<String> captureEvents(WebCrawlerConfig cfg) {
        Queue<String> names = new ConcurrentLinkedQueue<>();
        cfg.addEventListener(
                (EventListener<Event>) e -> names.add(e.getName()));
        return names;
    }

    private static final String LINKS = """
            <a href="page1.html">1</a> <a href="page2.html">2</a>""";

    // A home page linking to two pages.
    private static void whenSite(ClientAndServer client) {
        client.reset();
        client.when(request(HOME))
                .respond(response().withBody(LINKS, HTML_UTF_8));
        whenPages(client);
    }

    private static void whenHomeRedirectsTo(
            ClientAndServer client, String target) {
        client.reset();
        client.when(request(HOME)).respond(response().withStatusCode(302)
                .withHeader("Location", serverUrl(client, target)));
        client.when(request(REAL_HOME))
                .respond(response().withBody(LINKS, HTML_UTF_8));
        whenLogin(client);
        whenPages(client);
    }

    private static void whenEverythingRedirectsToLogin(
            ClientAndServer client) {
        client.reset();
        client.when(request().withPath("/startRef/(home|page).*"))
                .respond(response().withStatusCode(302)
                        .withHeader("Location", serverUrl(client, LOGIN)));
        whenLogin(client);
    }

    private static void whenLogin(ClientAndServer client) {
        client.when(request(LOGIN))
                .respond(response().withBody("Please log in.", HTML_UTF_8));
    }

    private static void whenPages(ClientAndServer client) {
        client.when(request().withPath("/startRef/page.*"))
                .respond(response().withBody("A page.", HTML_UTF_8));
    }
}

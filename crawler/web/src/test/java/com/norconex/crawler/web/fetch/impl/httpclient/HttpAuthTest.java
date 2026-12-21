/* Copyright 2015-2026 Norconex Inc.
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
package com.norconex.crawler.web.fetch.impl.httpclient;

import static com.norconex.crawler.web.mocks.MockWebsite.serverUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockserver.model.HttpRequest.request;
import static org.mockserver.model.HttpResponse.response;
import static org.mockserver.model.MediaType.HTML_UTF_8;
import static org.mockserver.model.Not.not;
import static org.mockserver.model.Parameter.param;
import static org.mockserver.model.ParameterBody.params;

import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.junit.jupiter.api.Timeout;
import org.mockserver.integration.ClientAndServer;
import org.mockserver.junit.jupiter.MockServerSettings;
import org.mockserver.matchers.Times;
import org.mockserver.model.HttpResponse;
import org.mockserver.model.HttpStatusCode;
import org.mockserver.verify.VerificationTimes;

import com.norconex.committer.core.impl.MemoryCommitter;
import com.norconex.commons.lang.security.Credentials;
import com.norconex.commons.lang.text.TextMatcher;
import com.norconex.crawler.web.WebCrawlerConfig;
import com.norconex.crawler.web.WebTestUtil;
import com.norconex.crawler.web.junit.WebCrawlingTest;
import com.norconex.crawler.web.junit.WebCrawlingTestCapturer;
import com.norconex.crawler.web.mocks.MockWebsite;

@MockServerSettings
@Timeout(60)
class HttpAuthTest {

    private final String loginFormPath = "/loginForm.html";
    private final String loginFormActionPath = "/loginFormAction";
    private final String wrongFormActionPath = "/wrongFormAction";
    private final String protectedPath = "/protected.html";

    @WebCrawlingTest
    void testBasicAuthentication(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var protectedUrl = serverUrl(client, protectedPath);

        // @formatter:off
        client
            .when(request(protectedPath)
                .withHeader(
                        "Authorization",
                        "Basic Z29vZHVzZXI6Z29vZHBhc3N3b3Jk"))
            .respond(response()
                .withBody("You got it!"));
        client
            .when(request(protectedPath))
            .respond(response()
                .withStatusCode(
                        HttpStatusCode.UNAUTHORIZED_401.code())
                .withHeader(
                        "WWW-Authenticate",
                        "realm=\"Test Realm\", charset=\"UTF-8\""));
        // @formatter:on

        // Good creds
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        var authCfg = new HttpAuthConfig();
        authCfg.setMethod(HttpAuthMethod.BASIC);
        authCfg.setPreemptive(true);
        authCfg.setCredentials(
                new Credentials("gooduser", "goodpassword"));
        fetchCfg.setAuthentication(authCfg);
        // Misc. unaffecting params that should not break
        fetchCfg.setSslProtocols(List.of("TLS 1.3"));
        fetchCfg.setETagDisabled(true);
        fetchCfg.setHstsDisabled(true);
        fetchCfg.setIfModifiedSinceDisabled(true);
        fetchCfg.setSniDisabled(true);
        cfg.setStartReferences(List.of(protectedUrl));
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();

        assertThat(mem.getUpsertCount()).isOne();
        var doc = mem.getUpsertRequests().get(0);
        assertThat(WebTestUtil.docText(doc)).isEqualTo("You got it!");

        // Bad creds
        authCfg = new HttpAuthConfig();
        authCfg.setMethod(HttpAuthMethod.BASIC);
        authCfg.setPreemptive(true);
        authCfg.setCredentials(
                new Credentials("baduser", "badpassword"));
        fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        fetchCfg.setAuthentication(authCfg);
        cfg.setStartReferences(List.of(protectedUrl));
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();

        assertThat(mem.getUpsertCount()).isZero();
    }

    @WebCrawlingTest
    void testFormAuthenticationUsingLoginPageWithGoodCredentials(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormUrl = serverUrl(client, loginFormPath);
        var protectedUrl = serverUrl(client, protectedPath);

        whenLoginRequired(client);

        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        fetchCfg.setAuthentication(authConfirm(
                loginFormUrl, "gooduser", "goodpassword"));
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();
        var doc = mem.getUpsertRequests().get(0);
        assertThat(WebTestUtil.docText(doc)).isEqualTo("You got it!");
    }

    @WebCrawlingTest
    void testFormAuthenticationUsingLoginPageWithBadCredentials(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormUrl = serverUrl(client, loginFormPath);
        var protectedUrl = serverUrl(client, protectedPath);

        whenLoginRequired(client);

        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        fetchCfg.setAuthentication(authConfirm(
                loginFormUrl, "baduser", "badpassword"));
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();

        assertThat(mem.getUpsertCount()).isZero();
    }

    @WebCrawlingTest
    void testFormAuthenticationUsingActionUrlWithGoodCredentials(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormActionUrl = serverUrl(client, loginFormActionPath);
        var protectedUrl = serverUrl(client, protectedPath);

        whenLoginRequired(client);

        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        var authCfg = authConfirm(
                loginFormActionUrl, "gooduser", "goodpassword");
        authCfg.setFormSelector(null);
        fetchCfg.setAuthentication(authCfg);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();

        assertThat(mem.getUpsertRequests()).isNotEmpty();
        var doc = mem.getUpsertRequests().get(0);
        assertThat(WebTestUtil.docText(doc)).isEqualTo("You got it!");
    }

    @WebCrawlingTest
    void testFormAuthenticationUsingActionUrlWithBadCredentials(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormActionUrl = serverUrl(client, loginFormActionPath);
        var protectedUrl = serverUrl(client, protectedPath);

        whenLoginRequired(client);

        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);
        var authCfg = authConfirm(
                loginFormActionUrl, "baduser", "badpassword");
        authCfg.setFormSelector(null);
        fetchCfg.setAuthentication(authCfg);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();

        assertThat(mem.getUpsertCount()).isZero();
    }

    // A login that stopped working (e.g., the password changed) is caught
    // before any document is processed, so nothing behind it is deleted.
    @WebCrawlingTest
    void testFormAuthenticationSuccessUrl_failedLogin_processesNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormUrl = serverUrl(client, loginFormPath);
        var protectedUrl = serverUrl(client, protectedPath);
        whenLoginRequired(client);
        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);

        // 1. working login, confirmed
        var authCfg = authConfirm(loginFormUrl, "gooduser", "goodpassword");
        authCfg.setFormSuccessUrl(protectedUrl);
        fetchCfg.setAuthentication(authCfg);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();
        assertThat(mem.getUpsertCount()).isOne();

        // 2. the password changed: the login cannot be confirmed, the
        // crawler stops without processing anything, and again next time
        for (var i = 0; i < 2; i++) {
            client.clear(request(protectedPath));
            whenProtectedPage(client);
            authCfg.setCredentials(new Credentials("gooduser", "changed"));
            mem = crawlAllowingFailure(cfg);
            assertThat(mem.getDeleteCount()).isZero();
            assertThat(mem.getUpsertCount()).isZero();
            // only requested once: by the login check, not by the crawl
            client.verify(request(protectedPath), VerificationTimes.once());
        }
    }

    @WebCrawlingTest
    void testFormAuthenticationSuccessText(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        var loginFormUrl = serverUrl(client, loginFormPath);
        var protectedUrl = serverUrl(client, protectedPath);
        whenLoginRequired(client);
        cfg.setStartReferences(List.of(protectedUrl));
        var fetchCfg = WebTestUtil.firstHttpFetcherConfig(cfg);

        // checked against the login response: good credentials
        var authCfg = authConfirm(loginFormUrl, "gooduser", "goodpassword");
        authCfg.setFormSuccessText(
                TextMatcher.basic("LOGIN SUCCESS").partial());
        fetchCfg.setAuthentication(authCfg);
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();
        assertThat(mem.getUpsertCount()).isOne();

        // bad credentials
        client.clear(request(protectedPath));
        whenProtectedPage(client);
        authCfg.setCredentials(new Credentials("baduser", "badpassword"));
        mem = crawlAllowingFailure(cfg);
        assertThat(mem.getUpsertCount()).isZero();
        assertThat(mem.getDeleteCount()).isZero();
        client.verify(request(protectedPath), VerificationTimes.never());
    }

    // A session that times out during the crawl: the crawler logs in again
    // and goes on, missing nothing.
    @WebCrawlingTest
    void testFormSessionEnding_logsInAgain_andGoesOn(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        whenSessionEndsAfter(client, 3, true);
        var authCfg = sessionAuth(client, cfg);

        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();

        assertThat(mem.getDeleteCount()).isZero();
        var texts = mem.getUpsertRequests().stream()
                .map(WebTestUtil::docText).toList();
        // every page, none of them the login page...
        assertThat(texts).hasSize(SITE_PAGES + 1)
                .allMatch(txt -> txt.startsWith("You got it!"))
                // ...from both login sessions: the pages that met the end of
                // the first were fetched again in the second
                .anyMatch(txt -> txt.contains("(first)"))
                .anyMatch(txt -> txt.contains("(second)"));
    }

    // The password changed during the crawl: logging in again fails, and
    // the crawler stops rather than going on logged out.
    @WebCrawlingTest
    void testFormSessionEnding_loginFailingAgain_stopsDeletingNothing(
            ClientAndServer client, WebCrawlerConfig cfg) {
        client.reset();
        whenSessionEndsAfter(client, 100, true);
        var authCfg = sessionAuth(client, cfg);
        authCfg.setFormSuccessText(
                TextMatcher.basic("LOGIN SUCCESS").partial());
        // all crawled, in a session that completes
        var mem = WebCrawlingTestCapturer.crawlAndCapture(cfg)
                .getCommitter();
        assertThat(mem.getUpsertCount()).isEqualTo(SITE_PAGES + 1);

        // next session: the session ends after 3 pages, and the password
        // no longer works
        client.reset();
        whenSessionEndsAfter(client, 3, false);
        mem = WebCrawlingTestCapturer.crawlAndCapture(cfg).getCommitter();
        // crawling on logged out, pages redirecting to the login page would
        // have been deleted
        assertThat(mem.getDeleteCount()).isZero();
    }

    private static final int SITE_PAGES = 5;
    private static final String SITE_PATH = "/site/";

    private HttpAuthConfig sessionAuth(
            ClientAndServer client, WebCrawlerConfig cfg) {
        cfg.setStartReferences(
                List.of(serverUrl(client, SITE_PATH + "index.html")));
        var authCfg = authConfirm(serverUrl(client, loginFormPath),
                "gooduser", "goodpassword");
        authCfg.setFormReloginMinInterval(Duration.ZERO);
        WebTestUtil.firstHttpFetcherConfig(cfg).setAuthentication(authCfg);
        return authCfg;
    }

    // A login giving a session cookie that works for a number of pages only,
    // after which pages redirect to the login page. Logging in again gives a
    // new session that does not end, unless the password changed.
    private void whenSessionEndsAfter(
            ClientAndServer client, int pages, boolean reloginWorks) {
        var links = IntStream.rangeClosed(1, SITE_PAGES)
                .mapToObj("<a href=\"page%s.html\">p</a>"::formatted)
                .collect(Collectors.joining(" "));
        client.when(request(loginFormPath)).respond(response().withBody("""
                <form id="thisOne" action="%s" method="POST">
                  <input type="text" name="THEusername">
                  <input type="password" name="THEpassword">
                </form>""".formatted(loginFormActionPath), HTML_UTF_8));
        client.when(request(loginFormActionPath).withMethod("POST"),
                Times.once()).respond(
                        response().withStatusCode(202)
                                .withBody("LOGIN SUCCESS")
                                .withCookie("userToken", "first"));
        client.when(request(loginFormActionPath).withMethod("POST"))
                .respond(reloginWorks
                        ? response().withStatusCode(202)
                                .withBody("LOGIN SUCCESS")
                                .withCookie("userToken", "second")
                        : response().withStatusCode(403)
                                .withBody("LOGIN FAILED"));
        client.when(request().withPath(SITE_PATH + ".*")
                .withCookie("userToken", "first"), Times.exactly(pages))
                .respond(response().withBody(
                        "You got it! (first) " + links, HTML_UTF_8));
        client.when(request().withPath(SITE_PATH + ".*")
                .withCookie("userToken", "second"))
                .respond(response().withBody(
                        "You got it! (second) " + links, HTML_UTF_8));
        client.when(request().withPath(SITE_PATH + ".*"))
                .respond(response().withStatusCode(302).withHeader(
                        "Location", serverUrl(client, loginFormPath)));
    }

    // The failed login ends the run with an error naming the cause.
    private static MemoryCommitter crawlAllowingFailure(
            WebCrawlerConfig cfg) {
        assertThatThrownBy(() -> WebCrawlingTestCapturer.crawlAndCapture(cfg))
                .satisfies(e -> assertThat(ExceptionUtils.getThrowableList(e))
                        .map(Throwable::getMessage)
                        .anyMatch(msg -> msg != null && msg.contains(
                                "FORM authentication failed")));
        return (MemoryCommitter) cfg.getCommitters().get(0);
    }

    private HttpAuthConfig authConfirm(
            String formUrl, String username, String password) {
        var authCfg = new HttpAuthConfig();
        authCfg.setCredentials(new Credentials(username, password));
        authCfg.setFormSelector("#thisOne");
        authCfg.setFormUsernameField("THEusername");
        authCfg.setFormPasswordField("THEpassword");
        authCfg.setMethod(HttpAuthMethod.FORM);
        authCfg.setUrl(formUrl);
        return authCfg;
    }

    private void whenLoginRequired(ClientAndServer client) {
        client
                .when(request(loginFormPath))
                .respond(
                        response()
                                .withBody(
                                        MockWebsite.htmlPage()
                                                .body(
                                                        """
                                                                <form id="notThisOne" action="%s">Not this one</form>
                                                                <form id="thisOne" action="%s" method="POST">
                                                                  Username: <input type="text=" name="THEusername"><br>
                                                                  Password: <input type="password=" name="THEpassword"><br>
                                                                  <input type="submit" value="Login"><br>
                                                                </form>
                                                                """
                                                                .formatted(
                                                                        wrongFormActionPath,
                                                                        loginFormActionPath))
                                                .build(),
                                        HTML_UTF_8));
        client
                .when(
                        request(wrongFormActionPath)
                                .withMethod("POST"))
                .respond(HttpResponse.notFoundResponse());
        client
                .when(
                        request(loginFormActionPath)
                                .withMethod("POST")
                                .withBody(
                                        params(
                                                param(
                                                        "THEusername",
                                                        "gooduser"),
                                                param(
                                                        "THEpassword",
                                                        "goodpassword"))))
                .respond(
                        response()
                                .withStatusCode(
                                        HttpStatusCode.ACCEPTED_202
                                                .code())
                                .withBody("LOGIN SUCCESS")
                                .withCookie("userToken",
                                        "joe"));

        client
                .when(
                        request(loginFormActionPath)
                                .withMethod("POST")
                                .withBody(
                                        not(
                                                params(
                                                        param(
                                                                "THEusername",
                                                                "gooduser"),
                                                        param(
                                                                "THEpassword",
                                                                "goodpassword")))))
                .respond(
                        response()
                                .withStatusCode(
                                        HttpStatusCode.FORBIDDEN_403
                                                .code())
                                .withBody("LOGIN FAILED"));

        whenProtectedPage(client);
    }

    private void whenProtectedPage(ClientAndServer client) {
        client
                .when(
                        request(protectedPath)
                                .withCookie("userToken",
                                        "joe"))
                .respond(
                        response()
                                .withBody("You got it!"));
        client
                .when(request(protectedPath))
                .respond(
                        response()
                                .withStatusCode(
                                        HttpStatusCode.FORBIDDEN_403
                                                .code())
                                .withBody("DENIED"));
    }
}

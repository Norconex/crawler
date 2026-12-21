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
package com.norconex.crawler.web.fetch.impl.httpclient;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.commons.io.IOUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.norconex.commons.lang.io.CachedInputStream;
import com.norconex.commons.lang.text.TextMatcher;
import com.norconex.crawler.core.cmd.crawl.ProcessingHaltedException;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.web.fetch.WebFetchResponse;
import com.norconex.importer.doc.Doc;

class FormLoginSessionTest {

    private static final String LOGIN_URL = "http://example.com/login";

    private HttpAuthConfig cfg;
    private AtomicInteger logins;
    private CrawlerSession crawlSession;

    @BeforeEach
    void setUp() {
        cfg = new HttpAuthConfig();
        cfg.setUrl(LOGIN_URL);
        cfg.setFormReloginMinInterval(Duration.ZERO);
        logins = new AtomicInteger();
        crawlSession = mock(CrawlerSession.class);
    }

    private FormLoginSession session(Runnable login) {
        var s = new FormLoginSession(cfg, login, crawlSession);
        s.start();
        return s;
    }

    private FormLoginSession session() {
        return session(logins::incrementAndGet);
    }

    private static WebFetchResponse response(int status, String redirect) {
        var resp = mock(WebFetchResponse.class);
        when(resp.getStatusCode()).thenReturn(status);
        when(resp.getRedirectTarget()).thenReturn(redirect);
        return resp;
    }

    @SuppressWarnings("resource")
    private static Doc doc(String content) {
        return new Doc("http://example.com/page").setInputStream(
                CachedInputStream.cache(
                        new ByteArrayInputStream(content.getBytes(UTF_8))));
    }

    @Test
    void start_logsInOnce() {
        var s = session();
        assertThat(logins).hasValue(1);
        assertThat(s.generation()).isOne();
    }

    @Test
    void isLoggedOut_unauthorized() {
        assertThat(session().isLoggedOut(response(401, null), doc("x")))
                .isTrue();
    }

    @Test
    void isLoggedOut_redirectToLoginUrl_ignoringQueryAndCase() {
        var s = session();
        assertThat(s.isLoggedOut(response(302,
                "HTTP://example.com/LOGIN?next=/page#top"), doc("")))
                        .isTrue();
        assertThat(s.isLoggedOut(
                response(302, "http://example.com/elsewhere"), doc("")))
                        .isFalse();
    }

    @Test
    void isLoggedOut_noLoginUrl_redirectIgnored() {
        cfg.setUrl(null);
        assertThat(session().isLoggedOut(
                response(302, LOGIN_URL), doc(""))).isFalse();
    }

    @Test
    void isLoggedOut_loggedOutText_contentStillReadable()
            throws IOException {
        cfg.setFormLoggedOutText(TextMatcher.basic("Please sign in")
                .partial());
        var s = session();

        var loggedOut = doc("<p>Please sign in</p>");
        assertThat(s.isLoggedOut(response(200, null), loggedOut)).isTrue();
        // content is rewound for whatever reads it next
        assertThat(IOUtils.toString(loggedOut.getInputStream(), UTF_8))
                .isEqualTo("<p>Please sign in</p>");

        assertThat(s.isLoggedOut(response(200, null), doc("Welcome")))
                .isFalse();
    }

    @Test
    void isLoggedOut_loggedOutTextUnset_contentNotRead() {
        assertThat(session().isLoggedOut(
                response(200, null), doc("Please sign in"))).isFalse();
    }

    @Test
    void relogin_logsInAgain() {
        var s = session();
        var seen = s.generation();
        assertThat(s.relogin(seen, "ref")).isTrue();
        assertThat(logins).hasValue(2);
        assertThat(s.generation()).isEqualTo(seen + 1);
    }

    @Test
    void relogin_alreadyDoneSinceRequest_onlyRetries() {
        var s = session();
        var seen = s.generation();
        s.relogin(seen, "ref1"); // another thread logged in meanwhile
        assertThat(s.relogin(seen, "ref2")).isTrue();
        assertThat(logins).hasValue(2);
    }

    @Test
    void relogin_tooSoon_keepsResponse() {
        cfg.setFormReloginMinInterval(Duration.ofHours(1));
        var s = session();
        assertThat(s.relogin(s.generation(), "ref")).isFalse();
        assertThat(logins).hasValue(1);
    }

    @Test
    void relogin_noMinInterval() {
        cfg.setFormReloginMinInterval(null);
        var s = session();
        assertThat(s.relogin(s.generation(), "ref")).isTrue();
        assertThat(logins).hasValue(2);
    }

    @Test
    void relogin_failing_stopsCrawler_andKeepsFailing() {
        var s = session(() -> {
            if (logins.incrementAndGet() > 1) {
                throw new IllegalStateException("bad password");
            }
        });
        var seen = s.generation();
        assertThatThrownBy(() -> s.relogin(seen, "ref"))
                .isInstanceOf(ProcessingHaltedException.class)
                .hasMessageContaining("bad password");
        verify(crawlSession).requestStop();

        // later attempts do not try logging in again
        assertThatThrownBy(() -> s.relogin(seen, "ref2"))
                .isInstanceOf(ProcessingHaltedException.class);
        assertThat(logins).hasValue(2);
    }

    @Test
    void relogin_failingOutsideCrawl_noSessionToStop() {
        var s = new FormLoginSession(cfg, () -> {
            if (logins.incrementAndGet() > 1) {
                throw new IllegalStateException("bad password");
            }
        }, null);
        s.start();
        assertThatThrownBy(() -> s.relogin(s.generation(), "ref"))
                .isInstanceOf(ProcessingHaltedException.class);
        verify(crawlSession, never()).requestStop();
    }
}

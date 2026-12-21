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

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.hc.core5.http.HttpStatus;

import com.norconex.crawler.core.cmd.crawl.ProcessingHaltedException;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.web.fetch.WebFetchResponse;
import com.norconex.importer.doc.Doc;

import lombok.extern.slf4j.Slf4j;

/**
 * Keeps a "form" authentication session alive during a crawl: spots
 * responses telling the session ended (e.g., timed out) and logs in again,
 * so the crawl goes on logged in. Without it, the rest of the crawl would
 * run logged out, and every document behind the login could be deleted or
 * overwritten. When logging in again fails, the crawler stops.
 */
@Slf4j
final class FormLoginSession {

    private final HttpAuthConfig authConfig;
    private final Runnable login;
    private final CrawlerSession crawlSession;

    // Incremented on every login: a fetch that started before the last
    // login does not need to log in again, only to be retried.
    private final AtomicLong generation = new AtomicLong();
    private long lastLoginMillis;
    private boolean failed;

    /**
     * @param authConfig "form" authentication configuration
     * @param login logs in, throwing an exception when it cannot
     * @param crawlSession crawl session, to stop when logging in fails
     *     ({@code null} outside a crawl)
     */
    FormLoginSession(HttpAuthConfig authConfig, Runnable login,
            CrawlerSession crawlSession) {
        this.authConfig = authConfig;
        this.login = login;
        this.crawlSession = crawlSession;
    }

    /** Logs in for the first time. */
    synchronized void start() {
        login.run();
        loggedIn();
    }

    long generation() {
        return generation.get();
    }

    /**
     * Whether a response tells the session ended: a 401 status, a redirect
     * to the login URL, or content matching
     * {@link HttpAuthConfig#getFormLoggedOutText()}.
     * @param response fetch response
     * @param doc fetched document
     * @return {@code true} if logged out
     */
    boolean isLoggedOut(WebFetchResponse response, Doc doc) {
        if (response.getStatusCode() == HttpStatus.SC_UNAUTHORIZED) {
            return true;
        }
        var target = response.getRedirectTarget();
        if (StringUtils.isNotBlank(target)
                && StringUtils.isNotBlank(authConfig.getUrl())
                && withoutQuery(target).equalsIgnoreCase(
                        withoutQuery(authConfig.getUrl()))) {
            return true;
        }
        var text = authConfig.getFormLoggedOutText();
        if (text != null && text.isSet() && doc.getInputStream() != null) {
            try {
                var in = doc.getInputStream();
                var content = IOUtils.toString(in, UTF_8);
                in.rewind();
                return text.matches(content);
            } catch (IOException e) {
                LOG.debug("Could not read content of {}.",
                        doc.getReference(), e);
            }
        }
        return false;
    }

    /**
     * Logs in again after a response told the session ended, unless it was
     * done already since the request was made, or was done too recently
     * (see {@link HttpAuthConfig#getFormReloginMinInterval()}).
     * @param seenGeneration {@link #generation()} when the request was made
     * @param reference the reference whose response told the session ended
     * @return {@code true} if the request should be made again
     * @throws ProcessingHaltedException if logging in again failed: the
     *     crawler is stopping
     */
    synchronized boolean relogin(long seenGeneration, String reference) {
        if (failed) {
            throw new ProcessingHaltedException(
                    "Not logged in: logging in again failed.");
        }
        if (generation.get() != seenGeneration) {
            return true;
        }
        var minInterval = authConfig.getFormReloginMinInterval();
        var sinceLast = System.currentTimeMillis() - lastLoginMillis;
        if (minInterval != null && sinceLast < minInterval.toMillis()) {
            LOG.warn("""
                    "{}" looks logged out, but the last login was only \
                    {} ago (formReloginMinInterval: {}): keeping the \
                    response as is.""", reference,
                    Duration.ofMillis(sinceLast), minInterval);
            return false;
        }
        LOG.info("The login session appears to have ended (from \"{}\"). "
                + "Logging in again.", reference);
        try {
            login.run();
        } catch (RuntimeException e) {
            failed = true;
            var msg = """
                    Could not log in again after the login session ended. \
                    The crawler stops rather than crawling without being \
                    logged in, which could have every document behind the \
                    login deleted or overwritten. Cause: %s\
                    """.formatted(e.getMessage());
            LOG.error(msg);
            if (crawlSession != null) {
                crawlSession.requestStop();
            }
            throw new ProcessingHaltedException(msg);
        }
        loggedIn();
        return true;
    }

    private void loggedIn() {
        lastLoginMillis = System.currentTimeMillis();
        generation.incrementAndGet();
    }

    private static String withoutQuery(String url) {
        return StringUtils.substringBefore(
                StringUtils.substringBefore(url, '#'), '?');
    }
}

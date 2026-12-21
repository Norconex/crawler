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
package com.norconex.crawler.core.cmd.crawl;

import java.util.Optional;

import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.cluster.CacheEntryUpdate;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.session.CrawlerSession;

import lombok.extern.slf4j.Slf4j;

/**
 * Keeps the number of deletion requests sent to committers in a crawl session
 * within what {@link CrawlerConfig#getMaxDeletions()} and
 * {@link CrawlerConfig#getMaxDeletionsPercent()} allow.
 * <p>
 * Every deletion is asked for here first. The count is shared by all nodes
 * and kept for the whole crawl session, so resuming a session in several runs
 * does not reset it. When a deletion would exceed a limit, it is refused and
 * the crawler stops: an error is logged and a
 * {@link CrawlerEvent#CRAWLER_DELETION_LIMIT_REACHED} event fired, once per
 * run. Nothing is counted when no limit is set.
 * </p>
 */
@Slf4j
public final class DeletionGuard {

    private static final String PREFIX = "deletion-guard.";
    static final String ATTR_BASELINE_COUNT = PREFIX + "baseline-count";
    static final String ATTR_DELETION_COUNT = PREFIX + "deletion-count";
    static final String ATTR_LIMIT_REACHED = PREFIX + "limit-reached";

    private DeletionGuard() {
    }

    /**
     * Records how many references the previous crawl session left, which
     * the percentage limit is measured against. Only the first run of a crawl
     * session records it: the number goes down as the crawl encounters
     * references again, so it must be taken before any is processed.
     * @param session the crawl session
     */
    public static void init(CrawlerSession session) {
        var attribs = session.getSessionAttributes();
        // Session attributes outlive crawl sessions: forget what previous
        // ones counted.
        var suffix = "@" + session.getCrawlSessionId();
        attribs.getCache().keys().stream()
                .filter(k -> k.startsWith(PREFIX) && !k.endsWith(suffix))
                .forEach(attribs.getCache()::remove);
        var baseline = session.getCrawlContext().getCrawlEntryLedger()
                .getBaselineCount();
        attribs.setStringIfAbsent(sessionKey(session, ATTR_BASELINE_COUNT),
                Long.toString(baseline));
    }

    /**
     * Asks permission to send deletion requests, counting them when given.
     * When refused, the limit is reported and the crawler stopped.
     * @param session the crawl session
     * @param count how many deletion requests are about to be sent
     * @param what what is about to be deleted, for the log
     * @return {@code true} if they may be sent
     */
    public static boolean tryAcquire(
            CrawlerSession session, long count, String what) {
        return tryAcquire(session, count, what, true);
    }

    /**
     * Asks permission to send deletion requests, counting them when given.
     * When refused, the limit is reported.
     * @param session the crawl session
     * @param count how many deletion requests are about to be sent
     * @param what what is about to be deleted, for the log
     * @param stopCrawler whether to stop the crawler when refused (not when
     *     the crawl is over already)
     * @return {@code true} if they may be sent
     */
    public static boolean tryAcquire(CrawlerSession session, long count,
            String what, boolean stopCrawler) {
        if (count <= 0) {
            return true;
        }
        var limit = getLimit(session);
        if (limit < 0) {
            return true;
        }
        var cache = session.getSessionAttributes().getCache();
        if (cache.update(sessionKey(session, ATTR_DELETION_COUNT),
                new AddIfWithinLimit(count, limit)).isPresent()) {
            return true;
        }
        limitReached(session, count, limit, what, stopCrawler);
        return false;
    }

    /**
     * Whether the given number of deletion requests would fit within the
     * limits, without counting them. When they would not, the limit is
     * reported and the crawler stopped.
     * @param session the crawl session
     * @param count how many deletion requests are planned
     * @param what what is planned to be deleted, for the log
     * @return {@code true} if they would fit
     */
    public static boolean checkPlanned(
            CrawlerSession session, long count, String what) {
        var limit = getLimit(session);
        if (limit < 0 || getDeletionCount(session) + count <= limit) {
            return true;
        }
        limitReached(session, count, limit, what, true);
        return false;
    }

    /**
     * The most deletion requests allowed in the current crawl session,
     * the lowest of both limits when both are set.
     * @param session the crawl session
     * @return the limit, or -1 if there is none
     */
    public static long getLimit(CrawlerSession session) {
        var cfg = session.getCrawlContext().getCrawlConfig();
        var limit = cfg.getMaxDeletions() >= 0 ? cfg.getMaxDeletions() : -1L;
        var percent = cfg.getMaxDeletionsPercent();
        if (percent >= 0) {
            var baseline = getBaselineCount(session);
            if (baseline > 0) {
                var percentLimit = (long) Math.floor(
                        baseline * Math.min(percent, 100d) / 100d);
                limit = limit < 0 ? percentLimit
                        : Math.min(limit, percentLimit);
            }
        }
        return limit;
    }

    /**
     * How many deletion requests were counted in the current crawl session.
     * Only those sent while a limit was set are counted.
     * @param session the crawl session
     * @return deletion count
     */
    public static long getDeletionCount(CrawlerSession session) {
        return parseLong(session.getSessionAttributes()
                .getString(sessionKey(session, ATTR_DELETION_COUNT)));
    }

    /**
     * Whether a deletion was refused in the current run.
     * @param session the crawl session
     * @return {@code true} if the limit was reached in this run
     */
    public static boolean isLimitReached(CrawlerSession session) {
        return session.getCrawlRunAttributes()
                .getString(ATTR_LIMIT_REACHED).isPresent();
    }

    static long getBaselineCount(CrawlerSession session) {
        return parseLong(session.getSessionAttributes()
                .getString(sessionKey(session, ATTR_BASELINE_COUNT)));
    }

    private static void limitReached(CrawlerSession session, long count,
            long limit, String what, boolean stopCrawler) {
        var cfg = session.getCrawlContext().getCrawlConfig();
        var msg = """
                Deletion limit reached: not sending %s (%s deletion \
                request(s)), as %s were already sent in this crawl session \
                and no more than %s are allowed (maxDeletions=%s, \
                maxDeletionsPercent=%s of %s references known when the \
                session began). This usually means something is wrong with \
                the source (e.g., unreachable, empty, or returning errors) \
                rather than that this many documents were removed. The \
                crawler stops, and the next run resumes the crawl session: \
                if these deletions are legitimate, raise the limit first.\
                """.formatted(what, count, getDeletionCount(session), limit,
                cfg.getMaxDeletions(), cfg.getMaxDeletionsPercent(),
                getBaselineCount(session));
        if (session.getCrawlRunAttributes()
                .setStringIfAbsent(ATTR_LIMIT_REACHED, msg)) {
            LOG.error(msg);
            session.fire(CrawlerEvent.builder()
                    .name(CrawlerEvent.CRAWLER_DELETION_LIMIT_REACHED)
                    .crawlSession(session)
                    .source(session)
                    .message(msg)
                    .build());
        } else {
            LOG.debug(msg);
        }
        if (stopCrawler) {
            session.requestStop();
        }
    }

    static String sessionKey(CrawlerSession session, String key) {
        return key + "@" + session.getCrawlSessionId();
    }

    private static long parseLong(Optional<String> value) {
        return value.map(Long::parseLong).orElse(0L);
    }

    /**
     * Adds to the deletion count, unless that exceeds the limit (then the
     * entry is left unchanged).
     */
    static final class AddIfWithinLimit implements CacheEntryUpdate<String> {
        private static final long serialVersionUID = 1L;
        private final long delta;
        private final long limit;

        AddIfWithinLimit(long delta, long limit) {
            this.delta = delta;
            this.limit = limit;
        }

        @Override
        public String apply(String current) {
            var next = (current == null ? 0L : Long.parseLong(current)) + delta;
            return next > limit ? null : Long.toString(next);
        }
    }
}

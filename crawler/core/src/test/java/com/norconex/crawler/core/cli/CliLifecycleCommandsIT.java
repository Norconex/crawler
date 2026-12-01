/* Copyright 2022-2026 Norconex Inc.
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
package com.norconex.crawler.core.cli;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.norconex.committer.core.CommitterEvent;
import com.norconex.committer.core.service.CommitterServiceEvent;
import com.norconex.commons.lang.event.Event;
import com.norconex.commons.lang.event.EventListener;
import com.norconex.crawler.core.CrawlerConfig;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.junit.CrawlerExecutionAssertions;
import com.norconex.crawler.core.junit.WithTestWatcherLogging;
import com.norconex.crawler.core.test.CrawlerTestDriver;
import com.norconex.crawler.core.test.standalone.StandaloneCliCrawlerLauncher;
import com.norconex.importer.ImporterEvent;
import com.sun.net.httpserver.HttpServer;

/**
 * CLI commands that execute full lifecycle except for actual crawling.
 * These verify that commands properly initialize, execute, and clean up
 * the crawler infrastructure.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS)
@WithTestWatcherLogging
class CliLifecycleCommandsIT {

    @TempDir
    private Path tempDir;

    @Test
    void testStartCommandEventSequence() {
        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("start"))
                .workDir(tempDir)
                .build()
                .launch(twoDocsConfig());

        assertThat(exit).isNotNull();
        assertThat(exit.isOK())
                .as("Crawler start command failed: %s",
                        exit.getStdErr())
                .isTrue();

        var events = exit.getEventNames();

        assertThat(events).containsSubsequence(
                CrawlerEvent.CRAWLER_RUN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_END,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_CRAWL_BEGIN);

        // A run, and within it a new crawl session. The run ends before its
        // session is closed (which is when the committers close).
        assertThat(events).containsSubsequence(
                CrawlerEvent.CRAWLER_RUN_BEGIN,
                CrawlerEvent.CRAWLER_SESSION_BEGIN,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_CRAWL_BEGIN,
                CrawlerEvent.CRAWLER_CRAWL_END,
                CrawlerEvent.CRAWLER_COMMAND_END,
                CrawlerEvent.CRAWLER_RUN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN);

        assertThat(events).containsSubsequence(
                CrawlerEvent.CRAWLER_CRAWL_END,
                CrawlerEvent.CRAWLER_COMMAND_END,
                CrawlerEvent.CRAWLER_RUN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_END);

        assertThat(events.stream()
                .filter(e -> e
                        .equals(CrawlerEvent.DOCUMENT_PROCESSING_END)
                        || e.equals(
                                CrawlerEvent.DOCUMENT_FINALIZING_BEGIN)
                        || e.equals(
                                CrawlerEvent.DOCUMENT_FINALIZING_END))
                .toList())
                        .containsExactlyInAnyOrder(
                                CrawlerEvent.DOCUMENT_PROCESSING_END,
                                CrawlerEvent.DOCUMENT_FINALIZING_BEGIN,
                                CrawlerEvent.DOCUMENT_FINALIZING_END,
                                CrawlerEvent.DOCUMENT_PROCESSING_END,
                                CrawlerEvent.DOCUMENT_FINALIZING_BEGIN,
                                CrawlerEvent.DOCUMENT_FINALIZING_END);
    }

    @Test
    void testCleanCommandEventSequence() {
        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("clean"))
                .workDir(tempDir)
                .build()
                .launch(twoDocsConfig());

        assertThat(exit.isOK()).isTrue();

        // Cleaning is a run, but not a crawl session.
        assertThat(exit.getEventNames()).contains(
                CrawlerEvent.CRAWLER_RUN_BEGIN, CrawlerEvent.CRAWLER_RUN_END)
                .doesNotContain(CrawlerEvent.CRAWLER_SESSION_BEGIN,
                        CrawlerEvent.CRAWLER_SESSION_END);

        CrawlerExecutionAssertions.assertEventSequence(
                exit.getEventNames(),
                CrawlerEvent.CRAWLER_RUN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_END,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_CLEAN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_CLEAN_BEGIN,
                CommitterEvent.COMMITTER_CLEAN_BEGIN,
                CommitterEvent.COMMITTER_CLEAN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLEAN_END,
                CrawlerEvent.CRAWLER_CLEAN_END,
                CrawlerEvent.CRAWLER_COMMAND_END,
                CrawlerEvent.CRAWLER_RUN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_END);
    }

    @Test
    void testStartCleanCommandEventSequence() {
        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("start", "-clean"))
                .workDir(tempDir)
                .build()
                .launch(oneDocConfig());

        assertThat(exit.isOK()).isTrue();
        var events = exit.getEventNames();

        assertThat(events).containsSubsequence(
                // Run start
                CrawlerEvent.CRAWLER_RUN_BEGIN,

                // Init
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_END,

                // Perform cleaning (first command)
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_CLEAN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_CLEAN_BEGIN,
                CommitterEvent.COMMITTER_CLEAN_BEGIN,
                CommitterEvent.COMMITTER_CLEAN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLEAN_END,
                CrawlerEvent.CRAWLER_CLEAN_END,
                CrawlerEvent.CRAWLER_COMMAND_END,

                // The crawl begins a new session (after the clean), then flows
                CrawlerEvent.CRAWLER_SESSION_BEGIN,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_CRAWL_BEGIN,
                CrawlerEvent.DOCUMENT_QUEUED,
                CrawlerEvent.DOCUMENT_PROCESSING_BEGIN,
                ImporterEvent.IMPORTER_HANDLER_BEGIN,
                ImporterEvent.IMPORTER_HANDLER_END,
                CrawlerEvent.DOCUMENT_IMPORTED,
                CommitterServiceEvent.COMMITTER_SERVICE_UPSERT_BEGIN,
                CommitterEvent.COMMITTER_ACCEPT_YES,
                CommitterEvent.COMMITTER_UPSERT_BEGIN,
                CommitterEvent.COMMITTER_UPSERT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_UPSERT_END,
                CrawlerEvent.CRAWLER_CRAWL_END,
                CrawlerEvent.CRAWLER_COMMAND_END,

                // Close
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_END);

        assertThat(events.stream()
                .filter(e -> e
                        .equals(CrawlerEvent.DOCUMENT_PROCESSING_END)
                        || e.equals(CrawlerEvent.DOCUMENT_FINALIZING_BEGIN)
                        || e.equals(CrawlerEvent.DOCUMENT_FINALIZING_END))
                .toList())
                        .containsExactlyInAnyOrder(
                                CrawlerEvent.DOCUMENT_PROCESSING_END,
                                CrawlerEvent.DOCUMENT_FINALIZING_BEGIN,
                                CrawlerEvent.DOCUMENT_FINALIZING_END);
    }

    @Test
    void testStoreExportCommandEventSequence() {
        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of(
                        "storeexport",
                        "-dir",
                        tempDir.resolve("exportdir")
                                .toString()))
                .workDir(tempDir)
                .printErrors(true)
                .build()
                .launch(twoDocsConfig());

        assertThat(exit.isOK()).isTrue();

        CrawlerExecutionAssertions.assertEventSequence(
                exit.getEventNames(),
                CrawlerEvent.CRAWLER_RUN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_END,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_STORE_EXPORT_BEGIN,
                CrawlerEvent.CRAWLER_STORE_EXPORT_END,
                CrawlerEvent.CRAWLER_COMMAND_END,
                CrawlerEvent.CRAWLER_RUN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_END);
    }

    @Test
    void testStoreImportCommandEventSequence() throws URISyntaxException {
        var file = Paths.get(getClass()
                .getResource("/cache/exported/test-store.zip")
                .toURI());

        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("storeimport", "-file",
                        file.toString()))
                .workDir(tempDir)
                .printErrors(false)
                .build()
                .launch(twoDocsConfig());

        assertThat(exit.isOK()).isTrue();

        CrawlerExecutionAssertions.assertEventSequence(
                exit.getEventNames(),
                CrawlerEvent.CRAWLER_RUN_BEGIN,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_BEGIN,
                CommitterEvent.COMMITTER_INIT_END,
                CommitterServiceEvent.COMMITTER_SERVICE_INIT_END,
                CrawlerEvent.CRAWLER_COMMAND_BEGIN,
                CrawlerEvent.CRAWLER_STORE_IMPORT_BEGIN,
                CrawlerEvent.CRAWLER_STORE_IMPORT_END,
                CrawlerEvent.CRAWLER_COMMAND_END,
                CrawlerEvent.CRAWLER_RUN_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_BEGIN,
                CommitterEvent.COMMITTER_CLOSE_END,
                CommitterServiceEvent.COMMITTER_SERVICE_CLOSE_END);
    }

    @Test
    void testStopCommandEventSequence() {
        // we are just testing that the CLI is launching, not that it actually
        // stopped, which is tested somewhere else.
        var exit = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("stop", "-url",
                        unavailableAdminUrl()))
                .workDir(tempDir)
                .printErrors(false)
                .build()
                .launch(twoDocsConfig());

        // Must fail because we target an explicit unreachable admin endpoint
        // rather than the default port-scan, which may find an unrelated local
        // crawler when tests run in a busy developer environment.
        assertThat(exit.isOK()).isFalse();

        assertThat(exit.getStdErr())
                .contains("Could not connect to crawler endpoint");
    }

    @Test
    void testStopCommandUsesDefaultPortScanWhenAdminServerExists()
            throws IOException {
        var server = startStopAdminServer();
        try {
            var config = twoDocsConfig();
            config.getClusterConfig()
                    .setAdminPort(server.getAddress()
                            .getPort());

            var exit = StandaloneCliCrawlerLauncher
                    .builder()
                    .args(List.of("stop"))
                    .workDir(tempDir)
                    .printErrors(false)
                    .build()
                    .launch(config);

            assertThat(exit.isOK()).isTrue();
            assertThat(exit.getStdErr())
                    .doesNotContain("Could not connect to crawler endpoint");
        } finally {
            server.stop(0);
        }
    }

    private String unavailableAdminUrl() {
        try (var socket = new ServerSocket(0)) {
            return "http://localhost:" + socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Could not allocate a temporary free port for test.",
                    e);
        }
    }

    private HttpServer startStopAdminServer() throws IOException {
        var server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/cluster/stop", exchange -> {
            try {
                var body = "ok".getBytes();
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } finally {
                exchange.close();
            }
        });
        server.start();
        return server;
    }

    private CrawlerConfig twoDocsConfig() {
        var config = new CrawlerConfig();
        config.setStartReferences(List.of(
                "http://example.com/test1",
                "http://example.com/test2"));
        config.setMaxDocuments(2);
        return config;
    }

    /**
     * What a session works out when it opens (is it resuming one, and how
     * many more documents may this run process) is out of date once the
     * history is cleared. A crawl that left work unfinished and is then
     * started with <code>-clean</code> must begin again from its start
     * references, not skip them as if it were resuming.
     */
    @Test
    void testStartCleanAfterAnUnfinishedCrawlStartsOverInsteadOfResuming() {
        var unfinished = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("start"))
                .workDir(tempDir)
                .build()
                .launch(oneDocConfig());
        assertThat(unfinished.isOK()).isTrue();

        var again = StandaloneCliCrawlerLauncher
                .builder()
                .args(List.of("start", "-clean"))
                .workDir(tempDir)
                .build()
                .launch(oneDocConfig());

        assertThat(again.isOK()).isTrue();
        assertThat(again.getEventNames()).containsSubsequence(
                CrawlerEvent.CRAWLER_CLEAN_END,
                CrawlerEvent.CRAWLER_CRAWL_BEGIN,
                CrawlerEvent.DOCUMENT_QUEUED,
                CrawlerEvent.DOCUMENT_PROCESSING_BEGIN);
    }

    /**
     * A crawl session is a crawl from begin to finish, however many runs it
     * takes: it begins with the first run and ends with the run that completes
     * it. Every run, whether it begins, resumes or completes a session, is told
     * apart by its own begin and end.
     */
    @Test
    void testSessionEventsAreForTheSessionAndRunEventsForEachRun() {
        // One document and a limit of one: the first run stops at the limit,
        // leaving the session unfinished, and the second resumes it and
        // finishes it.
        var first = StandaloneCliCrawlerLauncher.builder()
                .args(List.of("start")).workDir(tempDir).build()
                .launch(oneDocConfig());
        var second = StandaloneCliCrawlerLauncher.builder()
                .args(List.of("start")).workDir(tempDir).build()
                .launch(oneDocConfig());
        assertThat(first.isOK()).isTrue();
        assertThat(second.isOK()).isTrue();

        assertThat(first.getEventNames())
                .as("the run that begins the session")
                .containsSubsequence(CrawlerEvent.CRAWLER_RUN_BEGIN,
                        CrawlerEvent.CRAWLER_SESSION_BEGIN,
                        CrawlerEvent.CRAWLER_RUN_END)
                .as("it stopped, so the session is not over")
                .doesNotContain(CrawlerEvent.CRAWLER_SESSION_END);

        assertThat(second.getEventNames())
                .as("the run that resumes the session and completes it")
                .containsSubsequence(CrawlerEvent.CRAWLER_RUN_BEGIN,
                        CrawlerEvent.CRAWLER_SESSION_END,
                        CrawlerEvent.CRAWLER_RUN_END)
                .as("it is the same session, not a new one")
                .doesNotContain(CrawlerEvent.CRAWLER_SESSION_BEGIN);
    }

    /**
     * The crawl session is what says a crawl began from scratch: a run that
     * continues an unfinished crawl keeps its session id, and one started with
     * <code>-clean</code> must get a new one. Events alone cannot tell the two
     * apart (both crawl the start references), so this looks at the id itself.
     */
    @Test
    void testStartCleanAfterAnUnfinishedCrawlBeginsANewSession()
            throws IOException {
        // Proof that one start leaves the crawl unfinished: a second one
        // continues the same session. It uses its own folder, since that
        // second start would finish the crawl.
        var probe = Files.createDirectories(tempDir.resolve("probe"));
        var unfinished = launchAndGetSessionId(probe, "start");
        assertThat(launchAndGetSessionId(probe, "start"))
                .as("a plain start continues the unfinished session")
                .isEqualTo(unfinished);

        var scratch = Files.createDirectories(tempDir.resolve("scratch"));
        var first = launchAndGetSessionId(scratch, "start");
        var fromScratch = launchAndGetSessionId(scratch, "start", "-clean");

        assertThat(fromScratch)
                .as("start -clean begins a new session")
                .isNotEqualTo(first);
    }

    private String launchAndGetSessionId(Path workDir, String... args) {
        var driver = CrawlerTestDriver.create();
        var sessionIds = new ArrayList<String>();
        driver.eventManager().addListener((EventListener<Event>) event -> {
            if (event instanceof CrawlerEvent crawlerEvent
                    && CrawlerEvent.CRAWLER_CRAWL_BEGIN
                            .equals(crawlerEvent.getName())
                    && crawlerEvent.getCrawlSession() != null) {
                sessionIds.add(
                        crawlerEvent.getCrawlSession().getCrawlSessionId());
            }
        });
        var result = StandaloneCliCrawlerLauncher
                .builder()
                .crawlDriver(driver)
                .args(List.of(args))
                .workDir(workDir)
                .build()
                .launch(oneDocConfig());
        assertThat(result.isOK()).isTrue();
        assertThat(sessionIds).hasSize(1);
        return sessionIds.get(0);
    }

    private CrawlerConfig oneDocConfig() {
        var config = new CrawlerConfig();
        config.setNumThreads(1);
        config.setStartReferences(List.of(
                "http://example.com/test1"));
        config.setMaxDocuments(1);
        return config;
    }
}

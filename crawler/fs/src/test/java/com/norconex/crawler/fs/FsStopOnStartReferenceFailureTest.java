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
package com.norconex.crawler.fs;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.norconex.committer.core.impl.MemoryCommitter;
import com.norconex.commons.lang.event.Event;
import com.norconex.commons.lang.event.EventListener;
import com.norconex.crawler.core.Crawler;
import com.norconex.crawler.core.event.CrawlerEvent;

/**
 * A start reference that can no longer be read (here, a root folder that was
 * moved away, as an unmounted share would be) makes every file below it look
 * gone. With {@code stopOnStartReferenceFailure}, the crawler stops instead
 * of deleting them.
 */
@Timeout(240)
class FsStopOnStartReferenceFailureTest {

    @TempDir
    private Path tempDir;

    private Path data;
    private Path work;

    @BeforeEach
    void createTree() throws Exception {
        data = Files.createDirectories(tempDir.resolve("data"));
        work = Files.createDirectories(tempDir.resolve("work"));
        Files.writeString(data.resolve("a.txt"), "aaa");
        Files.writeString(data.resolve("b.txt"), "bbb");
    }

    private MemoryCommitter crawl(
            boolean stopOnStartReferenceFailure, Queue<String> events) {
        var mem = new MemoryCommitter();
        var config = new FsCrawlerConfig();
        config.setId("test")
                .setWorkDir(work)
                .setStartReferences(List.of(
                        data.toAbsolutePath().toUri().toString()
                                .replaceAll("/$", "")))
                .setStopOnStartReferenceFailure(stopOnStartReferenceFailure)
                .setCommitters(List.of(mem));
        config.addEventListener(
                (EventListener<Event>) e -> events.add(e.getName()));
        new Crawler(FsCrawlerDriverFactory.create(), config).crawl();
        return mem;
    }

    @Test
    void aMissingRootFolder_deletesEverything_byDefault() throws Exception {
        Queue<String> events = new ConcurrentLinkedQueue<>();
        assertThat(crawl(false, events).getUpsertCount()).isEqualTo(2);

        Files.move(data, tempDir.resolve("moved"));

        var mem = crawl(false, events);
        assertThat(mem.getDeleteCount()).isGreaterThanOrEqualTo(2);
        assertThat(events)
                .doesNotContain(CrawlerEvent.CRAWLER_START_REFERENCE_FAILED);
    }

    @Test
    void aMissingRootFolder_stopsTheCrawler_deletingNothing()
            throws Exception {
        Queue<String> events = new ConcurrentLinkedQueue<>();
        assertThat(crawl(true, events).getUpsertCount()).isEqualTo(2);
        assertThat(events)
                .doesNotContain(CrawlerEvent.CRAWLER_START_REFERENCE_FAILED);

        Files.move(data, tempDir.resolve("moved"));

        // the same again on resume, for as long as it is missing
        for (var i = 0; i < 2; i++) {
            events.clear();
            var mem = crawl(true, events);
            assertThat(mem.getDeleteCount()).isZero();
            assertThat(events)
                    .contains(CrawlerEvent.CRAWLER_START_REFERENCE_FAILED);
        }

        // back in place: the session resumes and completes, deleting nothing
        Files.move(tempDir.resolve("moved"), data);
        events.clear();
        var mem = crawl(true, events);
        assertThat(mem.getDeleteCount()).isZero();
        assertThat(events)
                .doesNotContain(CrawlerEvent.CRAWLER_START_REFERENCE_FAILED);

        // a file removed afterwards is still deleted as usual
        Files.delete(data.resolve("b.txt"));
        mem = crawl(true, events);
        assertThat(mem.getDeleteCount()).isEqualTo(1);
        assertThat(mem.getDeleteRequests().get(0).getReference())
                .endsWith("b.txt");
    }
}

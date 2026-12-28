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
package com.norconex.committer.core.batch.queue.impl;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.norconex.committer.core.CommitterContext;
import com.norconex.committer.core.CommitterException;
import com.norconex.committer.core.TestUtil;
import com.norconex.committer.core.batch.queue.impl.FsQueue.SplitBatch;

/**
 * A request that cannot be committed goes to the error directory alone: the
 * others of its batch are still committed.
 */
@Timeout(30)
class FsQueueFailedRequestTest {

    @TempDir
    private Path folder;

    @ParameterizedTest
    @CsvSource(
        {
                // splitBatch, batchSize, maxPerFolder
                "ONE, 5, 500",
                "HALF, 5, 500",
                // more requests per batch than per folder
                "ONE, 12, 5",
                "OFF, 12, 5",
        }
    )
    void noRequestIsLostWhenErrorsAreIgnored(
            SplitBatch splitBatch, int batchSize, int maxPerFolder)
            throws CommitterException, IOException {
        var committed = new TreeSet<String>();
        var bad = new ArrayList<String>();
        var queue = new FsQueue();
        queue.getConfiguration()
                .setBatchSize(batchSize)
                .setMaxPerFolder(maxPerFolder)
                .getOnCommitFailure()
                .setSplitBatch(splitBatch)
                .setIgnoreErrors(true);
        queue.init(
                CommitterContext.builder().setWorkDir(folder).build(),
                it -> {
                    var refs = new ArrayList<String>();
                    it.forEachRemaining(r -> refs.add(r.getReference()));
                    if (refs.stream().anyMatch(bad::contains)) {
                        throw new CommitterException("Rejected.");
                    }
                    committed.addAll(refs);
                });

        var all = new ArrayList<String>();
        for (var i = 0; i < batchSize; i++) {
            var request = TestUtil.upsertRequest(i + 1);
            all.add(request.getReference());
            // two bad ones, neither of them last
            if (i == 1 || i == batchSize - 2) {
                bad.add(request.getReference());
            }
            queue.queue(request);
        }
        queue.close();

        Set<String> expected = new TreeSet<>(all);
        // Without splitting, the whole batch is in error.
        var inError = splitBatch == SplitBatch.OFF ? all : List.copyOf(bad);
        expected.removeAll(inError);
        assertThat(committed).containsExactlyElementsOf(expected);
        try (var files = Files.walk(folder.resolve("error"))) {
            assertThat(files.filter(Files::isRegularFile))
                    .hasSize(inError.size());
        }
    }
}

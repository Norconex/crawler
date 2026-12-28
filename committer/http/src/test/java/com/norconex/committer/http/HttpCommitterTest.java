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
package com.norconex.committer.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import com.norconex.committer.core.CommitterContext;
import com.norconex.committer.core.CommitterException;
import com.norconex.committer.core.CommitterRequest;
import com.norconex.committer.core.DeleteRequest;
import com.norconex.committer.core.UpsertRequest;
import com.norconex.commons.lang.bean.BeanMapper;
import com.norconex.commons.lang.map.Properties;
import com.norconex.commons.lang.security.Credentials;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.json.JsonMapper;

@Timeout(30)
class HttpCommitterTest {

    record Received(
            String method, String contentType, String authorization,
            String apiKey, String body) {
    }

    private final List<Received> received = new CopyOnWriteArrayList<>();
    private final JsonMapper mapper = JsonMapper.builder().build();
    private HttpServer server;
    private volatile int status = 200;

    @TempDir
    private Path tempDir;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(
                InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            var headers = exchange.getRequestHeaders();
            received.add(new Received(
                    exchange.getRequestMethod(),
                    headers.getFirst("Content-Type"),
                    headers.getFirst("Authorization"),
                    headers.getFirst("X-Api-Key"),
                    new String(exchange.getRequestBody().readAllBytes(),
                            StandardCharsets.UTF_8)));
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void sendsUpsertsAndDeletionsInOrderAsJson() throws CommitterException {
        var committer = committer();
        var meta = new Properties();
        meta.add("title", "Héllo", "\"quoted\"");

        commit(committer,
                upsert("http://a", meta, "Some content"),
                new DeleteRequest("http://b", new Properties()));

        assertThat(received).singleElement().satisfies(r -> {
            assertThat(r.method()).isEqualTo("POST");
            assertThat(r.contentType()).startsWith("application/json");
            var entries = mapper.readTree(r.body());
            assertThat(entries.size()).isEqualTo(2);
            var upsert = entries.get(0).path("upsert");
            assertThat(upsert.path("reference").asString())
                    .isEqualTo("http://a");
            assertThat(upsert.path("content").asString())
                    .isEqualTo("Some content");
            assertThat(upsert.path("metadata").path("title").get(0).asString())
                    .isEqualTo("Héllo");
            assertThat(upsert.path("metadata").path("title").get(1).asString())
                    .isEqualTo("\"quoted\"");
            assertThat(entries.get(1).path("delete").path("reference")
                    .asString()).isEqualTo("http://b");
        });
    }

    @Test
    void sendsOneEntryPerLineAsNdjson() throws CommitterException {
        var committer = committer();
        committer.getConfiguration().setFormat(HttpPayloadFormat.NDJSON);

        commit(committer,
                upsert("http://a", new Properties(), "line1\nline2"),
                new DeleteRequest("http://b", new Properties()));

        assertThat(received).singleElement().satisfies(r -> {
            assertThat(r.contentType()).startsWith("application/x-ndjson");
            assertThat(r.body()).endsWith("\n");
            assertThat(r.body().split("\n")).hasSize(2).allSatisfy(
                    line -> assertThat(mapper.readTree(line).isObject())
                            .isTrue());
        });
    }

    @Test
    void sendsBasicCredentialsRatherThanBearerToken()
            throws CommitterException {
        var committer = committer();
        var creds = new Credentials();
        creds.setUsername("joe");
        creds.setPassword("secret");
        committer.getConfiguration().setCredentials(creds);
        committer.getConfiguration().setBearerToken("token");
        committer.getConfiguration().setHeader("X-Api-Key", "abc");

        commit(committer, upsert("http://a", new Properties(), "x"));

        assertThat(received).singleElement().satisfies(r -> {
            assertThat(r.authorization()).isEqualTo("Basic am9lOnNlY3JldA==");
            assertThat(r.apiKey()).isEqualTo("abc");
        });
    }

    @Test
    void customHeaderReplacesOursWhateverItsCase() throws CommitterException {
        var committer = committer();
        committer.getConfiguration().setBearerToken("token");
        committer.getConfiguration().setHeader("authorization", "Custom abc");
        committer.getConfiguration().setHeader("content-type", "text/plain");

        commit(committer, upsert("http://a", new Properties(), "x"));

        assertThat(received).singleElement().satisfies(r -> {
            assertThat(r.authorization()).isEqualTo("Custom abc");
            assertThat(r.contentType()).isEqualTo("text/plain");
        });
    }

    @Test
    void acceptedStatusIsASuccess() throws CommitterException {
        status = 202;
        commit(committer(), upsert("http://a", new Properties(), "x"));
        assertThat(received).hasSize(1);
    }

    @Test
    void otherStatusFailsWithoutRevealingTheQueryString() {
        status = 500;
        var committer = committer();
        committer.getConfiguration().setUrl(url() + "?key=hidden");

        assertThatThrownBy(() -> commit(
                committer, upsert("http://a", new Properties(), "x")))
                        .hasStackTraceContaining("HTTP 500")
                        .satisfies(e -> assertThat(stackTrace(e))
                                .doesNotContain("hidden"));
    }

    @Test
    void redirectIsAFailure() {
        status = 302;
        assertThatThrownBy(() -> commit(
                committer(), upsert("http://a", new Properties(), "x")))
                        .hasStackTraceContaining("HTTP 302");
    }

    @Test
    void splitsBatchesOverTheMaximumRequestSize() throws CommitterException {
        var committer = committer();
        committer.getConfiguration().setMaxRequestSize(250);

        commit(committer,
                upsert("http://a", new Properties(), "a".repeat(100)),
                upsert("http://b", new Properties(), "b".repeat(100)),
                upsert("http://c", new Properties(), "c".repeat(100)));

        assertThat(received).hasSize(3).allSatisfy(r -> assertThat(
                r.body().getBytes(StandardCharsets.UTF_8).length)
                        .isLessThanOrEqualTo(250));
    }

    @Test
    void requestCanBeExactlyTheMaximumSize() throws CommitterException {
        var committer = committer();
        commit(committer,
                upsert("http://a", new Properties(), "x"),
                upsert("http://b", new Properties(), "y"));
        var exact = received.get(0).body().length();
        received.clear();

        committer = committer();
        committer.getConfiguration().setMaxRequestSize(exact);
        commit(committer,
                upsert("http://a", new Properties(), "x"),
                upsert("http://b", new Properties(), "y"));
        assertThat(received).hasSize(1);
        received.clear();

        committer = committer();
        committer.getConfiguration().setMaxRequestSize(exact - 1L);
        commit(committer,
                upsert("http://a", new Properties(), "x"),
                upsert("http://b", new Properties(), "y"));
        assertThat(received).hasSize(2);
    }

    @Test
    void oversizedDocumentFailsAfterTheOthersAreSent() {
        var committer = committer();
        committer.getConfiguration().setMaxRequestSize(250);

        assertThatThrownBy(() -> commit(committer,
                upsert("http://big", new Properties(), "a".repeat(500)),
                upsert("http://small", new Properties(), "b")))
                        .hasStackTraceContaining("http://big");

        assertThat(received).singleElement().satisfies(r -> assertThat(r.body())
                .contains("http://small")
                .doesNotContain("http://big"));
    }

    @Test
    void oversizedDocumentCanBeSkipped() throws CommitterException {
        var committer = committer();
        committer.getConfiguration()
                .setMaxRequestSize(250)
                .setSkipOversizedDocuments(true);

        commit(committer,
                upsert("http://big", new Properties(), "a".repeat(500)));

        assertThat(received).isEmpty();
    }

    @Test
    void urlIsRequired() {
        var committer = new HttpCommitter();
        assertThatThrownBy(() -> committer.init(context()))
                .hasMessageContaining("url");
    }

    @Test
    void writesAndReadsItsConfiguration() {
        var committer = committer();
        var creds = new Credentials();
        creds.setUsername("joe");
        creds.setPassword("secret");
        committer.getConfiguration()
                .setFormat(HttpPayloadFormat.NDJSON)
                .setCredentials(creds)
                .setBearerToken("token")
                .setHeader("X-Api-Key", "abc")
                .setMaxRequestSize(123)
                .setSkipOversizedDocuments(true);

        BeanMapper.DEFAULT.assertWriteRead(committer);
    }

    private String url() {
        return "http://" + server.getAddress().getHostString() + ":"
                + server.getAddress().getPort() + "/ingest";
    }

    private HttpCommitter committer() {
        var committer = new HttpCommitter();
        committer.getConfiguration().setUrl(url());
        return committer;
    }

    private CommitterContext context() {
        return CommitterContext.builder().setWorkDir(tempDir).build();
    }

    private void commit(
            HttpCommitter committer,
            CommitterRequest... requests)
            throws CommitterException {
        committer.init(context());
        try {
            for (var request : requests) {
                if (request instanceof UpsertRequest upsert) {
                    committer.upsert(upsert);
                } else {
                    committer.delete((DeleteRequest) request);
                }
            }
        } finally {
            // The queue sends what is left of the batch when closing.
            committer.close();
        }
    }

    private static UpsertRequest upsert(
            String reference, Properties metadata, String content) {
        return new UpsertRequest(reference, metadata, new ByteArrayInputStream(
                content.getBytes(StandardCharsets.UTF_8)));
    }

    private static String stackTrace(Throwable e) {
        return org.apache.commons.lang3.exception.ExceptionUtils
                .getStackTrace(e);
    }
}

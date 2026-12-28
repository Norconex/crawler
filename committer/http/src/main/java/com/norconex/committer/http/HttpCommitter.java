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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.apache.commons.lang3.StringUtils;

import com.norconex.committer.core.CommitterException;
import com.norconex.committer.core.CommitterRequest;
import com.norconex.committer.core.CommitterUtil;
import com.norconex.committer.core.DeleteRequest;
import com.norconex.committer.core.UpsertRequest;
import com.norconex.committer.core.batch.AbstractBatchCommitter;
import com.norconex.commons.lang.encrypt.EncryptionUtil;

import lombok.AccessLevel;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.json.JsonMapper;

/**
 * <p>
 * Sends documents to an HTTP endpoint with <code>POST</code> requests, so
 * any application able to receive them can be a target: an ingestion
 * service, a serverless function, a gateway to a message queue, etc.
 * </p>
 *
 * <h2>Payload</h2>
 * <p>
 * Each request holds a batch of entries, in the order the crawler produced
 * them. An entry is either an upsert or a deletion:
 * </p>
 * <pre>
 * {"upsert":{"reference":"...","metadata":{"title":["..."]},"content":"..."}}
 * {"delete":{"reference":"...","metadata":{}}}
 * </pre>
 * <p>
 * With the <code>JSON</code> format (the default), the body is an array of
 * entries. With <code>NDJSON</code>, it has one entry per line. Content is
 * sent as UTF-8 text.
 * </p>
 *
 * <h2>Responses and delivery</h2>
 * <p>
 * Any 2xx status means the request was accepted, including
 * <code>202 Accepted</code>. Anything else, redirects included, fails the
 * batch, and the committer queue settings decide whether it is retried. A
 * batch that is retried may be sent again in part or in full, so the
 * receiver must accept the same entry more than once.
 * </p>
 *
 * <h2>Request size</h2>
 * <p>
 * A batch larger than <code>maxRequestSize</code> is split over several
 * requests. A document too large for a request of its own is not sent: the
 * batch fails after the other documents are sent, unless
 * <code>skipOversizedDocuments</code> is set, in which case it is only
 * logged. Whatever version of it the endpoint already received is left
 * there.
 * </p>
 */
@EqualsAndHashCode
@ToString
@Slf4j
public class HttpCommitter
        extends AbstractBatchCommitter<HttpCommitterConfig> {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    @Getter
    private final HttpCommitterConfig configuration =
            new HttpCommitterConfig();

    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    @Getter(value = AccessLevel.NONE)
    @Setter(value = AccessLevel.NONE)
    private HttpClient client;

    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    @Getter(value = AccessLevel.NONE)
    @Setter(value = AccessLevel.NONE)
    private HttpRequest.Builder requestTemplate;

    // The URL without its user info and query, which may hold secrets.
    @EqualsAndHashCode.Exclude
    @ToString.Exclude
    @Getter(value = AccessLevel.NONE)
    @Setter(value = AccessLevel.NONE)
    private String displayUrl;

    @Override
    protected void initBatchCommitter() throws CommitterException {
        var url = StringUtils.trimToEmpty(configuration.getUrl());
        if (!StringUtils.startsWithIgnoreCase(url, "http://")
                && !StringUtils.startsWithIgnoreCase(url, "https://")) {
            throw new CommitterException(
                    "A \"url\" starting with http:// or https:// is required.");
        }
        try {
            var uri = URI.create(url);
            displayUrl = uri.getScheme() + "://" + uri.getHost()
                    + (uri.getPort() < 0 ? "" : ":" + uri.getPort())
                    + StringUtils.defaultString(uri.getRawPath());
            requestTemplate = HttpRequest.newBuilder(uri)
                    .timeout(configuration.getSocketTimeout());
            headers().forEach(requestTemplate::header);
        } catch (IllegalArgumentException e) {
            throw new CommitterException(
                    "Invalid URL or HTTP header: " + e.getMessage(), e);
        }
        client = HttpClient.newBuilder()
                // Upgrading a clear-text connection to HTTP/2 confuses
                // some servers.
                .version(StringUtils.startsWithIgnoreCase(url, "https:")
                        ? HttpClient.Version.HTTP_2
                        : HttpClient.Version.HTTP_1_1)
                .connectTimeout(configuration.getConnectionTimeout())
                // Redirects would turn POST requests into GET.
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    @Override
    protected void commitBatch(Iterator<CommitterRequest> it)
            throws CommitterException {
        var max = configuration.getMaxRequestSize();
        var entries = new ArrayList<byte[]>();
        var oversized = new ArrayList<String>();
        // Size of the body so far: each entry plus a separator, plus one
        // for the brackets of a JSON array.
        var size = 1L;
        while (it.hasNext()) {
            var request = it.next();
            var entry = toEntry(request);
            var entrySize = entry.length + 1L;
            if (max > 0 && entrySize + 1 > max) {
                LOG.warn("Not sending \"{}\": at {} bytes, it is larger than "
                        + "the maximum request size of {} bytes.",
                        request.getReference(), entry.length, max);
                oversized.add(request.getReference());
                continue;
            }
            if (max > 0 && size + entrySize > max) {
                send(entries);
                entries.clear();
                size = 1L;
            }
            entries.add(entry);
            size += entrySize;
        }
        send(entries);

        if (!oversized.isEmpty()
                && !configuration.isSkipOversizedDocuments()) {
            throw new CommitterException(
                    "Documents larger than the maximum request size of " + max
                            + " bytes were not sent: " + oversized);
        }
    }

    @Override
    protected void closeBatchCommitter() throws CommitterException {
        if (client != null) {
            client.close();
            client = null;
        }
    }

    private byte[] toEntry(CommitterRequest request)
            throws CommitterException {
        var doc = new LinkedHashMap<String, Object>();
        doc.put("reference", request.getReference());
        var metadata = new LinkedHashMap<String, List<String>>();
        request.getMetadata().forEach(metadata::put);
        doc.put("metadata", metadata);

        String operation;
        if (request instanceof UpsertRequest) {
            operation = "upsert";
            doc.put("content", CommitterUtil.getContentAsString(request));
        } else if (request instanceof DeleteRequest) {
            operation = "delete";
        } else {
            throw new CommitterException("Unsupported request: " + request);
        }
        return MAPPER.writeValueAsBytes(Map.of(operation, doc));
    }

    private void send(List<byte[]> entries) throws CommitterException {
        if (entries.isEmpty()) {
            return;
        }
        var request = requestTemplate.copy()
                .POST(BodyPublishers.ofByteArray(toBody(entries)))
                .build();
        HttpResponse<String> response;
        try {
            response = client.send(
                    request, BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new CommitterException(
                    "Could not send documents to " + displayUrl, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CommitterException(
                    "Interrupted while sending documents to " + displayUrl, e);
        }
        if (response.statusCode() / 100 != 2) {
            throw new CommitterException("HTTP " + response.statusCode()
                    + " from " + displayUrl + ": " + StringUtils.abbreviate(
                            StringUtils.trimToEmpty(response.body()), 300));
        }
        LOG.info("Sent {} committer operations to {}.",
                entries.size(), displayUrl);
    }

    private byte[] toBody(List<byte[]> entries) {
        var json = configuration.getFormat() == HttpPayloadFormat.JSON;
        var body = new ByteArrayOutputStream();
        if (json) {
            body.write('[');
        }
        for (var i = 0; i < entries.size(); i++) {
            if (json && i > 0) {
                body.write(',');
            }
            body.writeBytes(entries.get(i));
            if (!json) {
                body.write('\n');
            }
        }
        if (json) {
            body.write(']');
        }
        return body.toByteArray();
    }

    private Map<String, String> headers() {
        // Header names are not case-sensitive: a custom one must replace ours.
        var headers =
                new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
        headers.put("Content-Type",
                configuration.getFormat() == HttpPayloadFormat.JSON
                        ? "application/json; charset=UTF-8"
                        : "application/x-ndjson; charset=UTF-8");
        var creds = configuration.getCredentials();
        if (creds.isSet()) {
            var basic = creds.getUsername() + ":"
                    + EncryptionUtil.decryptPassword(creds);
            headers.put("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
        } else if (StringUtils.isNotBlank(configuration.getBearerToken())) {
            headers.put("Authorization",
                    "Bearer " + configuration.getBearerToken());
        }
        headers.putAll(configuration.getHeaders());
        return headers;
    }
}

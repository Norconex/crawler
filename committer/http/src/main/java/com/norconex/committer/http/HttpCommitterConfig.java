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

import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.norconex.committer.core.batch.BaseBatchCommitterConfig;
import com.norconex.commons.lang.bean.jackson.JsonXmlMap;
import com.norconex.commons.lang.collection.CollectionUtil;
import com.norconex.commons.lang.security.Credentials;

import lombok.Data;
import lombok.NonNull;
import lombok.ToString;
import lombok.experimental.Accessors;

/**
 * <p>
 * Configuration for {@link HttpCommitter}.
 * </p>
 */
@Data
@Accessors(chain = true)
public class HttpCommitterConfig extends BaseBatchCommitterConfig {

    /** Default maximum size of a request body, in bytes (10 MiB). */
    public static final long DEFAULT_MAX_REQUEST_SIZE = 10L * 1024 * 1024;
    /** Default time to wait for a connection to be established */
    public static final Duration DEFAULT_CONNECTION_TIMEOUT =
            Duration.ofSeconds(10);
    /** Default time to wait for the endpoint to respond to a request */
    public static final Duration DEFAULT_SOCKET_TIMEOUT =
            Duration.ofSeconds(120);

    /** The URL documents are sent to with HTTP POST. */
    private String url;

    /** Format of the request body. Default is JSON. */
    @NonNull
    private HttpPayloadFormat format = HttpPayloadFormat.JSON;

    /** Basic authentication credentials. */
    private final Credentials credentials = new Credentials();

    /**
     * A token sent as an <code>Authorization: Bearer</code> header.
     * Ignored when basic authentication credentials are set.
     */
    @ToString.Exclude
    private String bearerToken;

    /**
     * Custom HTTP headers sent with every request. They override the
     * headers set by this committer.
     */
    @ToString.Exclude
    @JsonXmlMap(entryName = "header")
    private final Map<String, String> headers = new LinkedHashMap<>();

    /**
     * Maximum size of a request body, in bytes. A batch larger than this is
     * sent in several requests. Zero or less means no limit.
     */
    private long maxRequestSize = DEFAULT_MAX_REQUEST_SIZE;

    /**
     * Whether to skip, with a warning, a document that is larger than the
     * maximum request size on its own. By default, the batch fails once the
     * other documents are sent.
     */
    private boolean skipOversizedDocuments;

    /** Maximum time to wait for a connection to be established. */
    @NonNull
    private Duration connectionTimeout = DEFAULT_CONNECTION_TIMEOUT;

    /** Maximum time to wait for the endpoint to respond to a request. */
    @NonNull
    private Duration socketTimeout = DEFAULT_SOCKET_TIMEOUT;

    /**
     * Sets the basic authentication credentials.
     * @param credentials the credentials
     * @return this
     */
    public HttpCommitterConfig setCredentials(Credentials credentials) {
        this.credentials.copyFrom(credentials);
        return this;
    }

    /**
     * Gets the custom HTTP headers.
     * @return unmodifiable map of header names and values
     */
    public Map<String, String> getHeaders() {
        return Collections.unmodifiableMap(headers);
    }

    /**
     * Sets the custom HTTP headers.
     * @param headers header names and values
     * @return this
     */
    public HttpCommitterConfig setHeaders(Map<String, String> headers) {
        CollectionUtil.setAll(this.headers, headers);
        return this;
    }

    /**
     * Sets one custom HTTP header.
     * @param name header name
     * @param value header value
     * @return this
     */
    public HttpCommitterConfig setHeader(String name, String value) {
        headers.put(name, value);
        return this;
    }
}

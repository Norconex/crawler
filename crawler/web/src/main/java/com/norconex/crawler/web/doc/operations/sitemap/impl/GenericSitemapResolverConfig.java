/* Copyright 2019-2025 Norconex Inc.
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
package com.norconex.crawler.web.doc.operations.sitemap.impl;

import lombok.Data;
import lombok.experimental.Accessors;

/**
 * Configuration for {@link GenericSitemapResolver}.
 */
@Data
@Accessors(chain = true)
public class GenericSitemapResolverConfig {

    private boolean lenient;

    /**
     * <p>
     * Whether to stop the crawler when a start sitemap, or a sitemap it
     * points to, could not be read: a response other than 200 (404
     * included), an error fetching it, or invalid content. Default is
     * {@code false}: the error is logged and the crawl goes on without the
     * URLs of that sitemap.
     * </p>
     * <p>
     * Consider enabling it when your crawl relies on sitemaps to find its
     * documents, and especially when the orphans strategy is
     * {@code DELETE}: the documents of a sitemap that could not be read
     * once (e.g., a 503 response during a deployment) would otherwise be
     * deleted as orphans when the crawl completes. Stopping the crawler
     * leaves the crawl session incomplete, so orphans are not dealt with,
     * and the next run resumes it, reading the start sitemaps again.
     * </p>
     * <p>
     * Sitemaps discovered while crawling (e.g., from robots.txt) are not
     * concerned. Either way, a {@code SITEMAP_RESOLVE_ERROR} event is fired
     * when a sitemap could not be read.
     * </p>
     */
    private boolean stopOnStartSitemapFailure;
}

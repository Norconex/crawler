/* Copyright 2024-2026 Norconex Inc.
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

package com.norconex.crawler.web.doc.operations.sitemap;

import java.util.function.Consumer;

import com.norconex.crawler.core.fetch.Fetcher;
import com.norconex.crawler.core.session.CrawlerSession;
import com.norconex.crawler.web.ledger.WebCrawlerEntry;

import lombok.Builder;
import lombok.Data;
import lombok.With;

@Data
@Builder
public class SitemapContext {

    @With
    private final String location;
    private final Fetcher fetcher;
    private final Consumer<WebCrawlerEntry> urlConsumer;
    /**
     * The crawl session, or {@code null} when resolving outside of one.
     */
    private final CrawlerSession crawlSession;
    /**
     * Whether the sitemap is one of the configured start sitemaps, or one
     * they point to (a sitemap index child), as opposed to one discovered
     * while crawling.
     */
    private final boolean startSitemap;
}

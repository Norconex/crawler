/* Copyright 2015-2026 Norconex Inc.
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
package com.norconex.crawler.web.doc.pipelines.importer.stages;

import java.time.ZonedDateTime;
import java.util.Objects;

import org.apache.commons.lang3.StringUtils;

import com.norconex.crawler.core.CrawlerException;
import com.norconex.crawler.core.cmd.crawl.ProcessingHaltedException;
import com.norconex.crawler.core.doc.pipelines.importer.ImporterPipelineContext;
import com.norconex.crawler.core.doc.pipelines.importer.stages.AbstractImporterStage;
import com.norconex.crawler.core.event.CrawlerEvent;
import com.norconex.crawler.core.fetch.FetchDirective;
import com.norconex.crawler.core.fetch.FetchException;
import com.norconex.crawler.core.fetch.FetchUtil;
import com.norconex.crawler.core.ledger.ProcessingOutcome;
import com.norconex.crawler.web.doc.WebDocMetadata;
import com.norconex.crawler.web.doc.pipelines.importer.WebImporterPipelineUtil;
import com.norconex.crawler.web.event.WebCrawlerEvent;
import com.norconex.crawler.web.fetch.HttpMethod;
import com.norconex.crawler.web.fetch.WebFetchRequest;
import com.norconex.crawler.web.fetch.WebFetchResponse;
import com.norconex.crawler.web.ledger.WebCrawlerEntry;
import com.norconex.crawler.web.util.Web;
import com.norconex.importer.doc.DocMetaConstants;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;

/**
 * <p>Fetches (i.e. download for processing) a document and/or its metadata
 * (HTTP response headers) depending on supplied {@link HttpMethod}.</p>
 * @since 3.0.0 (Merge of former metadata and document fetcher stages).
 */
@Slf4j
public class HttpFetchStage extends AbstractImporterStage {

    private static final String ATTR_START_REFERENCE_REDIRECT_CHANGED =
            "start-reference-redirect-changed";

    public HttpFetchStage(@NonNull FetchDirective fetchDirective) {
        super(fetchDirective);
    }

    /**
     * Only does something if appropriate. For instance,
     * if a separate HTTP HEAD request was NOT required to be performed,
     * this method will never get invoked for a HEAD method.
     * @param pipeCtx pipeline context
     * @return <code>true</code> if we continue processing.
     */
    @Override
    protected boolean executeStage(ImporterPipelineContext pipeCtx) {
        // If stage is for a method that was disabled, skip
        if (!pipeCtx.isFetchDirectiveEnabled(getFetchDirective())) {
            return true;
        }

        var docContext = pipeCtx.getDocContext();
        var webEntry = (WebCrawlerEntry) docContext.getCurrentCrawlEntry();
        var doc = docContext.getDoc();
        var crawlSession = pipeCtx.getCrawlSession();
        var crawlContext = crawlSession.getCrawlContext();
        var fetcher = crawlContext.getFetcher();

        var httpMethod = FetchDirective.METADATA.is(getFetchDirective())
                ? HttpMethod.HEAD
                : HttpMethod.GET;

        WebFetchResponse response;
        try {
            var request = new WebFetchRequest(doc, httpMethod);
            request.setCrawlDocContext(pipeCtx.getDocContext());
            response = (WebFetchResponse) fetcher.fetch(request);
        } catch (FetchException e) {
            throw new CrawlerException("Could not fetch URL: "
                    + docContext.getReference(), e);
        }
        var originalOutcome = webEntry.getProcessingOutcome();
        var previousEntry =
                docContext.getPreviousCrawlEntry() instanceof WebCrawlerEntry e
                        ? e
                        : null;

        webEntry.setProcessedAt(ZonedDateTime.now());
        webEntry.setLastModified(webEntry.getLastModified() != null
                ? webEntry.getLastModified()
                : previousEntry != null
                        ? previousEntry.getLastModified()
                : null);
        webEntry.setContentType(doc.getContentType() != null
                ? doc.getContentType()
                : previousEntry != null
                        ? previousEntry.getContentType()
                : null);
        webEntry.setCharset(doc.getCharset() != null
                ? doc.getCharset()
                : previousEntry != null
                        ? previousEntry.getCharset()
                : null);

        //--- Add collector-specific metadata ---
        var meta = doc.getMetadata();
        meta.set(DocMetaConstants.CONTENT_TYPE, doc.getContentType());
        meta.set(DocMetaConstants.CONTENT_ENCODING, doc.getCharset());
        meta.set(
                WebDocMetadata.ORIGINAL_REFERENCE,
                webEntry.getReferenceTrail().isEmpty() ? null
                        : webEntry.getReferenceTrail().get(0));

        // Store HTTP status code/phrase for event listeners
        webEntry.setHttpStatusCode(response.getStatusCode());
        webEntry.setHttpReasonPhrase(response.getReasonPhrase());

        //-- Deal with redirects ---
        var redirectURL = response.getRedirectTarget();

        if (StringUtils.isNotBlank(redirectURL)) {
            haltIfStartReferenceRedirectChanged(
                    pipeCtx, webEntry, previousEntry, redirectURL);
            WebImporterPipelineUtil.queueRedirectURL(
                    pipeCtx, response, redirectURL);
            return false;
        }

        var outcome = response.getProcessingOutcome();
        webEntry.setProcessingOutcome(outcome);

        if (ProcessingOutcome.UNMODIFIED.equals(outcome)) {
            crawlSession.fire(
                    CrawlerEvent.builder()
                            .name(CrawlerEvent.REJECTED_UNMODIFIED)
                            .source(crawlSession)
                            .crawlSession(crawlSession)
                            .crawlEntry(webEntry)
                            .build());
            return false;
        }
        if (outcome != null && outcome.isGoodState()) {
            crawlSession.fire(CrawlerEvent.builder()
                    .name(FetchDirective.METADATA.is(
                            getFetchDirective())
                                    ? CrawlerEvent.DOCUMENT_METADATA_FETCHED
                                    : CrawlerEvent.DOCUMENT_FETCHED)
                    .source(crawlSession)
                    .crawlSession(crawlSession)
                    .crawlEntry(webEntry)
                    .build());
            return true;
        }

        String eventType;
        if (outcome != null && outcome.isOneOf(ProcessingOutcome.NOT_FOUND)) {
            eventType = CrawlerEvent.REJECTED_NOTFOUND;
        } else {
            eventType = CrawlerEvent.REJECTED_BAD_STATUS;
        }

        crawlSession.fire(
                CrawlerEvent.builder()
                        .name(eventType)
                        .source(crawlSession)
                        .crawlSession(crawlSession)
                        .crawlEntry(webEntry)
                        .build());

        // At this stage, the URL is either unsupported or with a bad status.
        // In either case, whether we break the pipeline or not (returning
        // false or true) depends on the fetch directives supported.
        return FetchUtil.shouldContinueOnBadStatus(
                crawlContext, originalOutcome,
                getFetchDirective());
    }

    // A start reference that served a page last time and now redirects, or
    // now redirects elsewhere, is typical of a site moved to a new domain or
    // of a login no longer accepted: when so configured, stop rather than
    // have what it led to deleted. The entry is left unfinished, for the
    // crawl session to try it again when it resumes.
    private static void haltIfStartReferenceRedirectChanged(
            ImporterPipelineContext pipeCtx,
            WebCrawlerEntry entry,
            WebCrawlerEntry previousEntry,
            String redirectURL) {
        var session = pipeCtx.getCrawlSession();
        if (!entry.isStartReference() || previousEntry == null
                || !Web.config(session.getCrawlContext())
                        .isStopOnStartReferenceRedirectChange()) {
            return;
        }
        // The previous outcome alone is not enough: a redirect may have
        // been recorded as DELETED since (its deletion sent), so its
        // recorded target is what is compared.
        var prevOutcome = previousEntry.getProcessingOutcome();
        var prevTarget = previousEntry.getRedirectTarget();
        String before;
        if (prevOutcome != null && prevOutcome.isGoodState()) {
            before = "did not redirect";
        } else if (StringUtils.isNotBlank(prevTarget)) {
            if (Objects.equals(prevTarget, redirectURL)) {
                return;
            }
            before = "redirected to \"%s\"".formatted(prevTarget);
        } else {
            // Nothing reliable to compare with (e.g., it failed).
            return;
        }
        var msg = """
                Start reference "%s" now redirects to "%s", while it %s \
                in the previous crawl session. The crawler stops rather \
                than treating the documents it led to as gone \
                (stopOnStartReferenceRedirectChange=true). If this change \
                is legitimate, update your start references.\
                """.formatted(entry.getReference(), redirectURL, before);
        if (session.getCrawlRunAttributes().setStringIfAbsent(
                ATTR_START_REFERENCE_REDIRECT_CHANGED, msg)) {
            LOG.error(msg);
            session.fire(CrawlerEvent.builder()
                    .name(WebCrawlerEvent.START_REFERENCE_REDIRECT_CHANGED)
                    .crawlSession(session)
                    .source(session)
                    .crawlEntry(entry)
                    .message(msg)
                    .build());
        } else {
            LOG.debug(msg);
        }
        session.requestStop();
        throw new ProcessingHaltedException(msg);
    }
}

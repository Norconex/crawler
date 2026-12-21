---
title: Crawler Flow
toc_max_heading_level: 3
---

# Crawler Flow

This page traces what actually happens to a reference, from the moment it is
queued to the moment it reaches your destination. It is the detailed companion
to [Crawl Pipeline](./crawl-pipeline.md), which covers the same ground in three
stages instead of thirty.

The flow is shown at four levels of zoom:

1. [The crawl session](#the-crawl-session) — the whole arc, start references to orphans
2. [The queue pipeline](#the-queue-pipeline) — how a reference earns its place in the queue
3. [The document pipeline](#the-document-pipeline) — fetching, filtering, and importing
4. [The committer pipeline](#the-committer-pipeline) — what happens on the way out

:::tip Working with these diagrams
Drag to pan, <kbd>Ctrl</kbd>+scroll (or pinch) to zoom, and use the toolbar to
reset or go full screen. **Click any stage to jump to its description.**

Amber marks what comes in, blue the crawler's own stages, green what leaves
successfully, and red anything dropped along the way.
:::

Every stage named here is a real class in the crawler source, and the order
shown is the order they are registered in `WebDocPipelines` and `FsPipelines`.

## The crawl session

A session queues the start references, works the queue until it is empty, and
then decides what to do about documents it saw last time but not this time.

The arc below is the session, not necessarily a single execution. If the crawler
is stopped or interrupted part-way, the next `crawl-web.sh start` (or
`crawl-fs.sh start`) resumes the same session and carries on from where it
stopped — see [Crawl Sessions and Runs](./sessions.md).

```mermaid
flowchart TB
  cli(["crawl-web.sh start<br/>crawl-fs.sh start"]) --> initial

  initial["Queue start references"]
  crawlDocs["Crawl documents<br/>until the queue is empty"]
  orphans{"Orphans<br/>strategy?"}
  queueDel["Queue orphans<br/>for deletion"]
  queueProc["Queue orphans<br/>for processing"]
  runDel["Work the queue<br/>deleting each entry"]
  runProc["Work the queue<br/>crawling each entry"]
  finish(["Session ends"])

  initial --> crawlDocs --> orphans
  orphans -->|DELETE| queueDel --> runDel --> finish
  orphans -->|PROCESS| queueProc --> runProc --> finish
  orphans -->|IGNORE| finish

  click initial href "#queue-start-references" "Queue start references" _self
  click crawlDocs href "#crawl-documents" "Crawl documents" _self
  click orphans href "#orphan-handling" "Orphan handling" _self
  click queueDel href "#orphan-handling" "Orphan handling" _self
  click queueProc href "#orphan-handling" "Orphan handling" _self
  click runDel href "#crawl-documents" "Crawl documents" _self
  click runProc href "#crawl-documents" "Crawl documents" _self

  class cli source
  class finish destination
```

### Queue start references

Reads `startReferences` and pushes each one through the
[queue pipeline](#the-queue-pipeline). This step deliberately runs on a **single node** even
in a cluster — the queue has to exist before anyone can work it.

Skipped when a session is being resumed: the queue is restored from the ledger
instead. The exception is a session whose start references were not all
queued (e.g., the crawler was stopped while queueing them, or a start sitemap
could not be read with `stopOnStartSitemapFailure` set): they are queued again,
references already known being ignored.

### Crawl documents

The main loop: pull an entry from the queue, run it through the
[document pipeline](#the-document-pipeline), then the [committer pipeline](#the-committer-pipeline), and
repeat until the queue is empty. This step is **distributed** — in a cluster
every node runs it against the shared queue, which is the whole of what
clustering changes about the flow. Nothing else on this page differs between a
standalone and a clustered run.

### Orphan handling

An **orphan** is a document present in the previous crawl session but not reached
in this one — typically because nothing links to it any more. That is only
evidence it is gone once the session has looked everywhere, so orphans are
dealt with only when the session completes. Nothing happens to them in a run
that ends early: one that reached `maxDocuments` or `maxCrawlDuration`, was
stopped, left references in the queue, or could not queue all its start
references. The next run resumes the session.
What happens next is set by `orphansStrategy`:

| Strategy | Effect |
| --- | --- |
| `IGNORE` | Leave them alone. The session ends after the main crawl. |
| `DELETE` | Requeue them, then send a delete to every committer. |
| `PROCESS` | Requeue them and crawl them again, in case they are still live. |

Only the orphans queued for deletion are deleted: whatever else may be in the
queue is crawled. When `maxDeletions` or `maxDeletionsPercent` is set and
deleting the orphans would exceed it, none are deleted and the crawler stops
(see [deletion limits](#deletion-limits)).

Orphan requeueing is skipped entirely on an incremental session configured with
`changeDiscovery: SOURCE_DELTA`, because in that mode the absence of a
reference does not prove the document is gone.

#### Documents split off from another

A document can be split into parts that go on as documents of their own: the
chunks of a long text, the entries of an archive, the attachments of an email.
Such a part cannot be fetched by its own reference, and it only exists as long
as its parent produces it. So a part is never an orphan on its own: what becomes
of it follows its parent.

| The parent, in this session | The parts it had in the previous one |
| --- | --- |
| Skipped because it is unchanged, or ended with a problem that may pass | Kept as they were. They are no longer orphans. |
| Processed again | Replaced by the ones it makes now. Those it no longer makes are deleted, whatever the `orphansStrategy`. |
| Deleted, or no longer wanted (rejected) | Deleted with it. |

The ledger keeps what this needs without holding the parts' references: an entry
has the reference of its parent, and a parent only how many parts it has. A part
whose parent is nowhere in the ledger can never be made again, and is deleted.
Ledgers written before this was kept do not know their parts, so the first
incremental session after an upgrade treats them as it used to: reset the crawl
state to have them known.

### Deletion limits

Something wrong with a source can look like documents having been removed: a
site returning errors or "not found" during an outage, a sitemap that cannot be
read, a share that is not mounted. To keep that from emptying a repository, set
`maxDeletions` (a number) or `maxDeletionsPercent` (of the documents processed by
the previous session). Every deletion request counts, whatever its reason
(orphans, spoiled references, rejected documents), across all the runs of a
crawl session.

When the next deletion would exceed the limit, it is not sent: the crawler logs
an error, fires `CRAWLER_DELETION_LIMIT_REACHED` and stops. The session stays
incomplete, and the next run stops again for as long as the limit is exceeded.
Once you have confirmed the deletions are legitimate, raise the limit and run
the crawler again.

When the source is reached through a few start references (a home page, a root
folder), you can also have the crawler stop as soon as one of them cannot be
read, with `stopOnStartReferenceFailure`. It then logs an error, fires
`CRAWLER_START_REFERENCE_FAILED` and stops, deleting nothing; the next run
tries again. The web crawler can also stop when a start reference now redirects
differently than in the previous session (a site moved to a new domain, a
login no longer accepted), with `stopOnStartReferenceRedirectChange`. For a
start sitemap, the web crawler's `GenericSitemapResolver` has
`stopOnStartSitemapFailure`.

## The queue pipeline

Before a reference is queued it has to survive this. The web crawler adds four
web-specific stages the file system crawler has no use for; the rest is shared.

```mermaid
flowchart TB
  ref(["Discovered reference"]) --> depth

  depth{"Within<br/>maxDepth?"}
  reffilter{"Reference<br/>filters"}
  robots{"Allowed by<br/>robots.txt?"}
  normalize["Normalize URL"]
  sitemap["Resolve sitemap<br/>for this host"]
  queued(["Queued"])
  rejected(["Rejected"])

  depth -->|yes| reffilter
  reffilter -->|accepted| robots
  robots -->|yes| normalize
  normalize --> sitemap
  sitemap --> queued

  depth -->|REJECTED_TOO_DEEP| rejected
  reffilter -->|REJECTED_FILTER| rejected
  robots -->|REJECTED_ROBOTS_TXT| rejected

  click depth href "#depth-validation" "Depth validation" _self
  click reffilter href "#reference-filters" "Reference filters" _self
  click robots href "#robotstxt-rules" "robots.txt rules" _self
  click normalize href "#url-normalizer" "URL normalizer" _self
  click sitemap href "#sitemap-resolution" "Sitemap resolution" _self
  click queued href "#queue-the-reference" "Queue the reference" _self

  class ref source
  class queued destination
  class rejected rejected
```

The file system crawler runs only **depth validation → reference filters →
queue**. Sitemaps, `robots.txt`, and URL normalization have no file system
equivalent.

### Depth validation

Rejects the reference if its depth exceeds `maxDepth`. A `maxDepth` below zero
means unlimited. Depth is counted from the start references, not from the site
root. Rejects as `REJECTED_TOO_DEEP`.

### Reference filters

Applies your `referenceFilters` to the reference string alone — no request has
been made yet, so this is the cheapest place to exclude anything you know you do
not want. Rejects as `REJECTED_FILTER`.

_File system crawler:_ `referenceFilters` judge **files** only. A folder is only
there to be browsed, so it is tested by its own `folderReferenceFilters`
instead, and a rejected folder is never listed, nor anything under it. That is
why a rule such as "only keep `.pdf`" does not reject the folders leading to
the PDFs. Start references are never filtered, whether they are a file or a
folder.

### robots.txt rules

_Web crawler only._ Applies the `Disallow` and `Allow` directives from the
site's `robots.txt`. Skipped entirely if you unset `robotsTxtProvider`. Rejects
as `REJECTED_ROBOTS_TXT`.

### URL normalizer

_Web crawler only._ Runs the configured `urlNormalizers`, so that the same page
reached by differently-written URLs is crawled once. The original URL is kept on
the entry's reference trail.

### Sitemap resolution

_Web crawler only._ On first contact with a host, tries to locate and read its
sitemap, adding what it finds to the queue. The result is cached per host so
this happens once per site, not once per URL. Skipped for references that came
from a sitemap in the first place.

### Queue the reference

Writes the entry to the crawl ledger. The ledger is what persists across
stop/start, and in a cluster it is shared by every node.

## The document pipeline

This is the long one. Its shape is driven by **fetch directives**: the crawler
can make a cheap metadata-only request first (an HTTP `HEAD`, or a file
attribute read) and decide from the response whether the full document is worth
fetching at all.

Stages marked *once only* run in the metadata pass when it is enabled, and in
the document pass when it is not — never twice.

```mermaid
flowchart TB
  start(["From the queue"]) --> recrawl

  recrawl{"Ready to<br/>re-crawl?"}
  delay["Wait out the<br/>politeness delay"]

  subgraph metaPass["Metadata pass — if the metadata directive is enabled"]
    direction TB
    fetchMeta["Fetch metadata<br/>HTTP HEAD"]
    metaFilter1{"Metadata<br/>filters"}
    canon1{"Canonical?"}
    sum1["Metadata checksum"]
    dedup1{"Already seen?"}
    fetchMeta --> metaFilter1 --> canon1 --> sum1 --> dedup1
  end

  subgraph docPass["Document pass"]
    direction TB
    fetchDoc["Fetch document<br/>HTTP GET"]
    canon2{"Canonical?"}
    rmeta["Read robots meta tags"]
    links["Extract links<br/>queue what is in scope"]
    noindex{"noindex?"}
    metaFilter2{"Metadata filters"}
    sum2["Metadata checksum"]
    dedup2{"Already seen?"}
    docFilter{"Document<br/>filters"}
    preimport["Pre-import consumers"]
    importer["Importer<br/>parse, transform, split"]
    fetchDoc --> canon2 --> rmeta --> links --> noindex --> metaFilter2
    metaFilter2 --> sum2 --> dedup2 --> docFilter --> preimport --> importer
  end

  recrawl -->|yes| delay --> fetchMeta
  dedup1 -->|no| fetchDoc
  importer --> out(["To the committer pipeline"])

  rejected(["Rejected"])
  recrawl -->|REJECTED_PREMATURE| rejected
  fetchMeta -->|"NOTFOUND / BAD_STATUS"| rejected
  metaFilter1 -->|REJECTED_FILTER| rejected
  canon1 -->|REJECTED_NONCANONICAL| rejected
  dedup1 -->|REJECTED_DUPLICATE| rejected
  fetchDoc -->|"NOTFOUND / BAD_STATUS / UNMODIFIED"| rejected
  canon2 -->|REJECTED_NONCANONICAL| rejected
  noindex -->|REJECTED_ROBOTS_META_NOINDEX| rejected
  metaFilter2 -->|REJECTED_FILTER| rejected
  dedup2 -->|REJECTED_DUPLICATE| rejected
  docFilter -->|REJECTED_FILTER| rejected
  importer -->|REJECTED_IMPORT| rejected

  click recrawl href "#recrawlable-resolver" "Recrawlable resolver" _self
  click delay href "#delay-resolver" "Delay resolver" _self
  click fetchMeta href "#fetch" "Fetch" _self
  click fetchDoc href "#fetch" "Fetch" _self
  click metaFilter1 href "#metadata-filters" "Metadata filters" _self
  click metaFilter2 href "#metadata-filters" "Metadata filters" _self
  click canon1 href "#canonical-check" "Canonical check" _self
  click canon2 href "#canonical-check" "Canonical check" _self
  click sum1 href "#metadata-checksum" "Metadata checksum" _self
  click sum2 href "#metadata-checksum" "Metadata checksum" _self
  click dedup1 href "#metadata-dedup" "Metadata dedup" _self
  click dedup2 href "#metadata-dedup" "Metadata dedup" _self
  click rmeta href "#robots-meta-tags" "Robots meta tags" _self
  click links href "#link-extraction" "Link extraction" _self
  click noindex href "#robots-meta-tags" "Robots meta tags" _self
  click docFilter href "#document-filters" "Document filters" _self
  click preimport href "#pre-import-consumers" "Pre-import consumers" _self
  click importer href "#import" "Import" _self

  class start source
  class out destination
  class rejected rejected
```

### Recrawlable resolver

_Web crawler only._ On an incremental session, asks the `recrawlableResolver` whether this
document is due to be fetched again — from sitemap `changefreq`/`lastmod`, or
from the minimum frequencies you configure. Documents that are not due are
dropped here, before any request is made. Rejects as `REJECTED_PREMATURE`. See
[Crawl Sessions and Runs](./sessions.md#controlling-re-crawl-eligibility-web-crawler-only).

### Delay resolver

_Web crawler only._ Blocks until the configured politeness delay for this site
has elapsed. This is the stage that keeps the crawler from hammering a host.

### Fetch

Runs the configured fetchers for the current directive — an HTTP `HEAD` or `GET`
for the web crawler, a metadata or content read for the file system crawler. A
stage whose directive is disabled does nothing. Rejects as `REJECTED_NOTFOUND`
or `REJECTED_BAD_STATUS`; the document fetch may also reject as
`REJECTED_UNMODIFIED` when the server answers `304`.

### Metadata filters

_Once only._ Applies your `metadataFilters` to whatever fields are known so far.
With the metadata directive enabled, this is your chance to reject a document
from its headers alone — before spending a `GET` on it. Rejects as
`REJECTED_FILTER`.

`GenericMetadataFilter` matches text. To compare numbers and dates (a size, a
modification date) use `ConditionMetadataFilter`, which can also combine several
tests.

Enabling the metadata directive (`metadataFetchSupport`) has a cost. On the web
crawler it means a `HEAD` request in addition to the `GET` for every page, and
servers do not always return `Content-Length` or `Last-Modified`. Leave it
disabled unless you have a good reason, such as skipping very large files you
would rather not download.

_File system crawler:_ `metadataFilters` judge **files** only. Folders have
their own `folderMetadataFilters`, which see the dates and flags a folder has
(`crawler.lastModified`, `crawler.creationTime`, `crawler.hidden`,
`crawler.symbolicLink`), but no size. Start references are never filtered.

### Canonical check

_Web crawler only._ If the document declares a different URL as canonical, this
copy is rejected and the canonical one is queued instead. Runs after both the
`HEAD` (`Link` header) and the `GET` (`<link rel="canonical">`). Rejects as
`REJECTED_NONCANONICAL`.

### Metadata checksum

_Once only._ Computes a checksum from the metadata using the configured
`metadataChecksummer`. On an incremental session, an unchanged checksum means the
document is skipped as `REJECTED_UNMODIFIED`.

### Metadata dedup

_Once only._ If deduplication is on, checks whether another document in this
same session already produced this metadata checksum. Rejects as
`REJECTED_DUPLICATE`.

### Robots meta tags

_Web crawler only._ Reads the page's robots directives — the `<meta name="robots">`
tag and `X-Robots-Tag` header — in one stage, then acts on `noindex` in another.
The gap between them is deliberate: link extraction sits in between, so a page
marked `noindex` can still contribute its links unless it is also `nofollow`.
Rejects as `REJECTED_ROBOTS_META_NOINDEX`.

### Link extraction

_Web crawler only._ Pulls links from the document and sends the in-scope ones
back to the [queue pipeline](#the-queue-pipeline). This runs **before** the importer on
purpose: importing may rewrite or strip content, and links found in the original
markup would be lost by then.

### Document filters

Applies your `documentFilters`, which unlike metadata filters can inspect the
content itself. Rejects as `REJECTED_FILTER`.

### Pre-import consumers

Runs any `preImportConsumers` you have configured — arbitrary code with access
to the fetched document, just before parsing. Fires `DOCUMENT_PREIMPORTED`.

### Import

Hands the document to the **Importer**: parsing, transformers, splitters, and
conditions. This is a pipeline in its own right — see
[Document Processing](./document-processing.md). A document the Importer rejects
comes back as `REJECTED_IMPORT`.

### The file system pipeline

Same skeleton, minus everything web-specific, plus one stage of its own:

```mermaid
flowchart TB
  start(["From the queue"]) --> fetchMeta

  subgraph metaPass["Metadata pass — if enabled"]
    direction TB
    fetchMeta["Fetch file attributes"]
    metaFilter1{"Metadata filters"}
    folders1["Extract child paths"]
    sum1["Metadata checksum"]
    dedup1{"Already seen?"}
    fetchMeta --> metaFilter1 --> folders1 --> sum1 --> dedup1
  end

  subgraph docPass["Document pass"]
    direction TB
    fetchDoc["Fetch file content"]
    metaFilter2{"Metadata filters"}
    folders2["Extract child paths"]
    sum2["Metadata checksum"]
    dedup2{"Already seen?"}
    docFilter{"Document filters"}
    preimport["Pre-import consumers"]
    importer["Importer"]
    fetchDoc --> metaFilter2 --> folders2 --> sum2 --> dedup2
    dedup2 --> docFilter --> preimport --> importer
  end

  dedup1 --> fetchDoc
  importer --> out(["To the committer pipeline"])

  click folders1 href "#child-path-extraction" "Child path extraction" _self
  click folders2 href "#child-path-extraction" "Child path extraction" _self
  click fetchMeta href "#fetch" "Fetch" _self
  click fetchDoc href "#fetch" "Fetch" _self
  click importer href "#import" "Import" _self

  class start source
  class out destination
```

#### Child path extraction

_File system crawler only._ When the reference is a folder, lists its children
and queues them. It sits immediately after the metadata filters so that
rejecting a folder also skips everything inside it — filter out
`/archive/` once, with `folderReferenceFilters` or `folderMetadataFilters`, and
its whole subtree is never listed. Folders are never sent to a committer.

## The committer pipeline

The document has been imported. What is left is deciding whether it is worth
sending, and sending it.

```mermaid
flowchart TB
  imported(["Imported document"]) --> sum

  sum["Document checksum"]
  dedup{"Already seen<br/>this content?"}
  post["Post-import consumers"]
  postlinks["Queue post-import links"]
  commit["Send to committers"]
  done(["Committed"])
  rejected(["Rejected"])

  sum --> dedup
  dedup -->|no| post --> postlinks --> commit --> done
  sum -->|REJECTED_UNMODIFIED| rejected
  dedup -->|REJECTED_DUPLICATE| rejected

  click sum href "#document-checksum" "Document checksum" _self
  click dedup href "#document-dedup" "Document dedup" _self
  click post href "#post-import-consumers" "Post-import consumers" _self
  click postlinks href "#post-import-links" "Post-import links" _self
  click commit href "#send-to-committers" "Send to committers" _self

  class imported source
  class done destination
  class rejected rejected
```

### Document checksum

Computes a checksum over the imported content using `documentChecksummer`. On an
incremental session this is the last and most reliable chance to notice the document
has not actually changed, since it is based on parsed content rather than
headers. Rejects as `REJECTED_UNMODIFIED`.

### Document dedup

Catches two different references whose *content* is identical — the same
document served under two URLs, or the same file in two folders. Rejects as
`REJECTED_DUPLICATE`.

### Post-import consumers

Runs any `postImportConsumers`: your code, with the finished document, right
before it is handed over. Fires `DOCUMENT_POSTIMPORTED`.

### Post-import links

_Web crawler only._ Queues URLs found in metadata fields matching
`postImportLinks`. This is how links produced *by* the importer — extracted from
a PDF, say — get crawled, having appeared too late for the
[link extraction stage](#link-extraction).

### Send to committers

Hands the document to every configured committer as an **upsert**. Deletions
take a shorter path: an orphan queued for deletion goes straight to the
committers without an import. See [Integrations](/integrations) for the
available destinations.

## Rejection outcomes

Every rejection above fires an event you can listen for. Useful when a document
you expected is missing and you need to know which stage dropped it — each event
carries the reference and the filter or stage responsible.

| Event | Meaning |
| --- | --- |
| `REJECTED_TOO_DEEP` | Beyond `maxDepth`. |
| `REJECTED_FILTER` | A reference, metadata, or document filter said no. |
| `REJECTED_ROBOTS_TXT` | Disallowed by the site's `robots.txt`. |
| `REJECTED_ROBOTS_META_NOINDEX` | The page asked not to be indexed. |
| `REJECTED_NONCANONICAL` | Another URL is the canonical one. |
| `REJECTED_PREMATURE` | Not yet due for re-crawl. |
| `REJECTED_NOTFOUND` | `404`, or the file is gone. |
| `REJECTED_BAD_STATUS` | Any other unusable response. |
| `REJECTED_UNMODIFIED` | Unchanged since the last crawl. |
| `REJECTED_DUPLICATE` | Same checksum as another document this session. |
| `REJECTED_IMPORT` | The Importer rejected it, usually via a `Reject` handler. |
| `REJECTED_ERROR` | Something threw. |
| `REJECTED_ACL` | A file's permissions were asked for but could not be read in full, and `rejectIncompleteAcl` is on. |

To act on these, register an event listener — see
[Extending the Crawler](./extending.md).

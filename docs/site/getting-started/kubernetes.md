---
title: Kubernetes
---

# Run Norconex Crawler on Kubernetes

The official [Docker image](./docker.md) can run as a Kubernetes `CronJob`.
Here is a setup for a web crawler that runs every night. Replace
`<your-version>` with an image tag from the
[Docker page](./docker.md#tags-and-release-channels).

_Originally contributed by [Mark Massoud](https://github.com/markmssd)._

## Example

```yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: example-docs-crawler
data:
  crawl.yaml: |
    id: example-docs
    startReferencesSitemaps:
      - https://docs.example.com/sitemap.xml
    maxDepth: 0
    numThreads: 2
    committers:
      - class: ElasticsearchCommitter
        nodes: [http://elasticsearch:9200]
        indexName: example-docs
---
# Keeps the crawl data between runs.
apiVersion: v1
kind: PersistentVolumeClaim
metadata:
  name: example-docs-crawler
spec:
  accessModes: [ReadWriteOnce]
  resources:
    requests:
      storage: 10Gi
---
apiVersion: batch/v1
kind: CronJob
metadata:
  name: example-docs-crawler
spec:
  # Every day at 03:00.
  schedule: "0 3 * * *"
  # One run at a time.
  concurrencyPolicy: Forbid
  jobTemplate:
    spec:
      # No retry, the next run resumes.
      backoffLimit: 0
      template:
        spec:
          restartPolicy: Never
          containers:
            - name: crawler
              image: norconex/crawler-web:<your-version>
              env:
                # Location of the config file.
                - name: COLLECTOR_CONFIG_DIR
                  value: /config
                - name: COLLECTOR_CONFIG_FILE
                  value: crawl.yaml
              volumeMounts:
                - name: config
                  mountPath: /config
                - name: work
                  mountPath: /opt/norconex/crawler/work
          volumes:
            - name: config
              configMap:
                name: example-docs-crawler
            - name: work
              persistentVolumeClaim:
                claimName: example-docs-crawler
```

## Configuration

The image starts the crawler with the file
`${COLLECTOR_CONFIG_DIR}/${COLLECTOR_CONFIG_FILE}`. Mount the `ConfigMap`
anywhere and point the two variables at it.

## Crawl data

The crawler writes its crawl data to `/opt/norconex/crawler/work`, in a folder
named after the crawler `id`. Put a persistent volume there. If you don't, each
run starts from nothing: it crawls and commits every page again, and it cannot
resume an [unfinished session](../concepts/sessions.md).

To force a crawl from scratch, delete that folder from the volume before the
next run.

`ReadWriteOnce` works in this example because there is one crawler, and
`concurrencyPolicy: Forbid` keeps it to one pod at a time. With several
crawlers, the easy way is one claim per crawler. They can also share one
volume, since each crawler only writes to its own folder. A `ReadWriteOnce`
volume can only be mounted on one node though, so crawlers that run at the same
time must be scheduled on the same node (with pod affinity), or the volume must
be `ReadWriteMany`.

## Schedule

Each start of the `CronJob` is one crawl run. If the previous session did not
complete, for example because it reached `maxDocuments` or the pod was
stopped, the run resumes it. See
[Scheduling](../concepts/sessions.md#scheduling-external).

Do not start a second run of the same crawler while one is in progress. It
fails at startup with an error such as `MVStoreException: The file is locked`.
`concurrencyPolicy: Forbid` prevents this for scheduled runs, but not for a
`Job` you create by hand from the `CronJob`.

## Metrics for Prometheus

The crawler exposes its counters over JMX when it is started with
`-DenableJMX=true`. To get them into Prometheus, load the
[Prometheus JMX exporter](https://github.com/prometheus/jmx_exporter) as a Java
agent. The image does not include the agent, so an init container downloads it.

Add the exporter rules to the `ConfigMap`:

```yaml
  metrics.yaml: |
    lowercaseOutputName: true
    includeObjectNames: ["com.norconex.*:*"]
    rules:
      - pattern: 'com\.norconex\.crawler\.core\.context\.CrawlerContext<.*crawler="?([^",]+)"?.*><>(Queued|Processing|Processed|Baseline)Count'
        name: norconex_crawler_$2
        labels: { crawler: "$1" }
        type: GAUGE
      - pattern: 'com\.norconex\.crawler\.core\.context\.CrawlerContext<.*crawler="?([^",]+)"?, key=([^>,]+)><>EventCounts'
        name: norconex_crawler_events
        labels: { crawler: "$1", event: "$2" }
        type: COUNTER
```

And add this to the pod template of the `CronJob`:

```yaml
        metadata:
          labels:
            app: example-docs-crawler
        spec:
          initContainers:
            - name: metrics
              image: curlimages/curl:8.24.0
              command: [curl, -fsSLo, /metrics/agent.jar, https://github.com/prometheus/jmx_exporter/releases/download/1.7.0/jmx_prometheus_javaagent-1.7.0.jar]
              volumeMounts:
                - name: metrics
                  mountPath: /metrics
          containers:
            - name: crawler
              env:
                - name: JAVA_TOOL_OPTIONS
                  value: -DenableJMX=true -javaagent:/metrics/agent.jar=9404:/config/metrics.yaml
              ports:
                - name: metrics
                  containerPort: 9404
              volumeMounts:
                - name: metrics
                  mountPath: /metrics
          volumes:
            - name: metrics
              emptyDir: {}
```

The pod then serves these metrics on port `9404` at `/metrics` for as long as
the crawl runs. Each one has a `crawler` label with the crawler `id`.

| Metric | Description |
| --- | --- |
| `norconex_crawler_queued` | References waiting in the queue |
| `norconex_crawler_processing` | References being processed |
| `norconex_crawler_processed` | References processed in the session |
| `norconex_crawler_baseline` | References known from the previous session |
| `norconex_crawler_events_total` | Count of each crawler event, such as `DOCUMENT_FETCHED` or `REJECTED_FILTER` |

With the [Prometheus Operator](https://prometheus-operator.dev/), a
`PodMonitor` scrapes them:

```yaml
apiVersion: monitoring.coreos.com/v1
kind: PodMonitor
metadata:
  name: example-docs-crawler
spec:
  selector:
    matchLabels:
      app: example-docs-crawler
  podMetricsEndpoints:
    - port: metrics
```

The pod is gone when the crawl ends, so the scrape interval must be shorter
than a crawl.

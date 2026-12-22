---
title: Docker
---

# Run Norconex Crawler with Docker

This page covers the recommended Docker workflow for Norconex Crawler v4.

## Image locations

Official images are published to both registries:

- Docker Hub: `norconex/crawler-web`, `norconex/crawler-fs`, `norconex/crawler-web-playwright`
- GitHub Container Registry (GHCR): `ghcr.io/norconex/crawler-web`, `ghcr.io/norconex/crawler-fs`, `ghcr.io/norconex/crawler-web-playwright`

Registry pages:

- https://hub.docker.com/u/norconex
- https://github.com/orgs/Norconex/packages

## Tags and release channels

Stable releases are published to both registries with these tags:

- `latest`
- major version (example: `4`)
- minor version (example: `4.1`)
- full version (example: `4.1.2`)

Pre-releases (betas and release candidates) are published to the same
registries, but **only under their exact version tag** — for example
`norconex/crawler-web:4.0.0-beta-1`. They never take `latest`, `4`, or `4.1`,
so those moving tags always resolve to the newest *stable* build.

An `edge` tag is also published from the `main` branch to GHCR only:

- `ghcr.io/norconex/crawler-web:edge`
- `ghcr.io/norconex/crawler-fs:edge`
- `ghcr.io/norconex/crawler-web-playwright:edge`

Use stable tags for production, reserve pre-release tags for evaluation, and
use `edge` only for testing against unreleased changes.

:::note[During the v4 beta]
Version 4.0.0 has not been released yet, so there is **no `latest` tag on
Docker Hub**. Until it ships, replace `:latest` in the examples below with the
current pre-release tag — the [download page](/download) always shows it.
:::

## Quick run (docker run)

### Web crawler

```bash
docker run --rm \
  -v "${PWD}:/opt/norconex/crawler/configs" \
  -v "${PWD}/logs:/opt/norconex/crawler/logs" \
  -e CRAWLER_CONFIG_FILE=my-web-crawl.yaml \
  norconex/crawler-web:latest
```

### File system crawler

```bash
docker run --rm \
  -v "${PWD}:/opt/norconex/crawler/configs" \
  -v "${PWD}/logs:/opt/norconex/crawler/logs" \
  -e CRAWLER_CONFIG_FILE=my-fs-crawl.yaml \
  norconex/crawler-fs:latest
```

## Docker Compose examples

### Compose: web crawler

Create `docker-compose.web.yml`:

```yaml
services:
  crawler-web:
    image: norconex/crawler-web:latest
    environment:
      CRAWLER_CONFIG_FILE: my-web-crawl.yaml
    volumes:
      - ./configs:/opt/norconex/crawler/configs
      - ./logs:/opt/norconex/crawler/logs
```

Run:

```bash
docker compose -f docker-compose.web.yml up
```

### Compose: file system crawler

Create `docker-compose.fs.yml`:

```yaml
services:
  crawler-fs:
    image: norconex/crawler-fs:latest
    environment:
      CRAWLER_CONFIG_FILE: my-fs-crawl.yaml
    volumes:
      - ./configs:/opt/norconex/crawler/configs
      - ./logs:/opt/norconex/crawler/logs
      - ./data:/data
```

Use paths under `/data` in your crawler config, for example:

```yaml
startReferences:
  - /data
```

Run:

```bash
docker compose -f docker-compose.fs.yml up
```

## Playwright image and remote browser

Use `crawler-web-playwright` when your web crawl uses Playwright-based rendering.
A remote Selenium Grid or compatible remote browser is typically used alongside it.

Example pull:

```bash
docker pull norconex/crawler-web-playwright:latest
```

### Compose: crawler-web-playwright + Selenium browser

Create `docker-compose.web-playwright-selenium.yml`:

```yaml
services:
  selenium:
    image: selenium/standalone-chromium:latest
    shm_size: 2gb
    ports:
      - "4444:4444"

  crawler-web-playwright:
    image: norconex/crawler-web-playwright:latest
    depends_on:
      - selenium
    environment:
      CRAWLER_CONFIG_FILE: my-web-crawl.yaml
    volumes:
      - ./configs:/opt/norconex/crawler/configs
      - ./logs:/opt/norconex/crawler/logs
```

In `configs/my-web-crawl.yaml`, use `WebDriverFetcher` and point
`remoteURL` to the Selenium service:

```yaml
fetchers:
  - class: WebDriverFetcher
    browser: CHROME
    remoteURL: http://selenium:4444/wd/hub
```

Run:

```bash
docker compose -f docker-compose.web-playwright-selenium.yml up
```

Notes:

- The `crawler-web-playwright` image includes Playwright and browser-automation dependencies.
- The `selenium` service name is resolvable from the crawler container on the same compose network.

### Compose: crawler-web-playwright + Selenium Grid (hub + node)

Create `docker-compose.web-playwright-grid.yml`:

```yaml
services:
  selenium-hub:
    image: selenium/hub:latest
    ports:
      - "4444:4444"

  selenium-node-chromium:
    image: selenium/node-chromium:latest
    shm_size: 2gb
    depends_on:
      - selenium-hub
    environment:
      SE_EVENT_BUS_HOST: selenium-hub
      SE_EVENT_BUS_PUBLISH_PORT: 4442
      SE_EVENT_BUS_SUBSCRIBE_PORT: 4443

  crawler-web-playwright:
    image: norconex/crawler-web-playwright:latest
    depends_on:
      - selenium-hub
      - selenium-node-chromium
    environment:
      CRAWLER_CONFIG_FILE: my-web-crawl.yaml
    volumes:
      - ./configs:/opt/norconex/crawler/configs
      - ./logs:/opt/norconex/crawler/logs
```

In `configs/my-web-crawl.yaml`, point `remoteURL` to the hub service:

```yaml
fetchers:
  - class: WebDriverFetcher
    browser: CHROME
    remoteURL: http://selenium-hub:4444/wd/hub
```

Run:

```bash
docker compose -f docker-compose.web-playwright-grid.yml up
```

## Environment variables

| Variable | Description |
| --- | --- |
| `CRAWLER_CONFIG_DIR` | Directory holding the configuration file (default `/opt/norconex/crawler/configs`) |
| `CRAWLER_CONFIG_FILE` | Configuration file name (default `crawler-config.xml`) |
| `CRAWLER_LOG_DIR` | Log directory (default `/opt/norconex/crawler/logs`) |
| `CRAWLER_METRICS_PORT` | When set, enables JMX and serves Prometheus metrics at `/metrics` on this port |
| `CRAWLER_METRICS_RULES` | Your own JMX exporter rules file, replacing the bundled one |
| `CRAWLER_ENABLE_JMX` | Set to `true` to enable JMX without the Prometheus exporter |

## Committers in Docker vs ZIP

Docker images already include external committer JARs, so no additional committer
installation is required.

For ZIP-based installs, external committers must be downloaded separately
(`nx-committer-<name>-<version>.zip`) and copied to the crawler `lib/` directory.

## Tips

- Keep config files in a dedicated `configs/` folder and mount it read-only when possible.
- Persist logs by mounting `/opt/norconex/crawler/logs`.
- Pin a version tag for repeatable production deployments.

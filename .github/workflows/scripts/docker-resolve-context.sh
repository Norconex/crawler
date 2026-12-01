#!/usr/bin/env bash
# Resolves how a Docker image is published (release, edge or skip), its version
# and its tags. Shared by the per-platform build jobs and the manifest merge job
# of docker-publish.yaml so both always agree.
#
# Inputs (environment):
#   IMAGE          image name, e.g. crawler-web
#   INPUT_VERSION  optional version from workflow_dispatch
#   EVENT_NAME     github.event_name
#   GH_TOKEN       token for `gh release list` (scheduled rebuilds)
#
# Outputs (appended to $GITHUB_OUTPUT):
#   mode         release | edge | skip
#   version      version, or "edge"
#   prerelease   true | false (release mode only)
#   names        comma-separated image names, without tag (registries pushed to)
#   tags         comma-separated fully qualified tags
set -euo pipefail

IS_TAG=$([[ "${GITHUB_REF}" == refs/tags/* ]] && echo true || echo false)
HAS_VERSION=$([[ -n "${INPUT_VERSION:-}" ]] && echo true || echo false)
IS_SCHEDULE=$([[ "${EVENT_NAME}" == "schedule" ]] && echo true || echo false)
VERSION=""

if [[ "$IS_TAG" == "true" ]] || [[ "$HAS_VERSION" == "true" ]]; then
  VERSION="${INPUT_VERSION:-}"
  [[ -z "$VERSION" ]] && VERSION="${GITHUB_REF_NAME#v}"
elif [[ "$IS_SCHEDULE" == "true" ]]; then
  # Scheduled rebuild: resolve the latest published stable release.
  # The crawler code is unchanged; only base image layers (OS/JRE) are refreshed.
  VERSION=$(gh release list \
    --exclude-pre-releases --limit 1 \
    --json tagName -q '.[0].tagName | ltrimstr("v")')
  if [[ -z "$VERSION" ]]; then
    # No final release exists yet (pre-releases are excluded above), so there
    # is no stable image to refresh. Emit mode=skip and let later steps guard
    # on it.
    echo "No stable release found; nothing to rebuild."
    echo "mode=skip" >> "$GITHUB_OUTPUT"
    exit 0
  fi
  echo "Scheduled rebuild targeting release v${VERSION}"
fi

GHCR_IMG="ghcr.io/${GITHUB_REPOSITORY_OWNER,,}/${IMAGE}"

if [[ -n "$VERSION" ]]; then
  DOCKERHUB_IMG="norconex/${IMAGE}"
  echo "mode=release" >> "$GITHUB_OUTPUT"
  echo "version=${VERSION}" >> "$GITHUB_OUTPUT"
  echo "names=${DOCKERHUB_IMG},${GHCR_IMG}" >> "$GITHUB_OUTPUT"

  # The moving tags (latest, MAJOR, MAJOR.MINOR) are reserved for final
  # releases. A pre-release (e.g. 4.0.0-beta, 4.0.0-rc1) publishes ONLY its
  # exact version tag, so "docker pull norconex/crawler-web" keeps resolving to
  # the newest stable build.
  if [[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
    MAJOR="${VERSION%%.*}"
    MINOR="${VERSION%.*}"
    echo "prerelease=false" >> "$GITHUB_OUTPUT"
    echo "tags=${DOCKERHUB_IMG}:${VERSION},${DOCKERHUB_IMG}:${MINOR},${DOCKERHUB_IMG}:${MAJOR},${DOCKERHUB_IMG}:latest,${GHCR_IMG}:${VERSION},${GHCR_IMG}:${MINOR},${GHCR_IMG}:${MAJOR},${GHCR_IMG}:latest" >> "$GITHUB_OUTPUT"
  else
    echo "prerelease=true" >> "$GITHUB_OUTPUT"
    echo "tags=${DOCKERHUB_IMG}:${VERSION},${GHCR_IMG}:${VERSION}" >> "$GITHUB_OUTPUT"
  fi
else
  echo "mode=edge" >> "$GITHUB_OUTPUT"
  echo "version=edge" >> "$GITHUB_OUTPUT"
  echo "names=${GHCR_IMG}" >> "$GITHUB_OUTPUT"
  echo "tags=${GHCR_IMG}:edge" >> "$GITHUB_OUTPUT"
fi

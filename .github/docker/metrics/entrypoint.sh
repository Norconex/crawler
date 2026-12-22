#!/bin/sh
# Optional Prometheus metrics: when CRAWLER_METRICS_PORT is set, enable JMX and
# load the bundled Prometheus JMX exporter agent, serving /metrics on that port.
if [ -n "${CRAWLER_METRICS_PORT}" ]; then
  export CRAWLER_ENABLE_JMX=true
  export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS} -javaagent:/opt/norconex/metrics/jmx_prometheus_javaagent.jar=${CRAWLER_METRICS_PORT}:${CRAWLER_METRICS_RULES:-/opt/norconex/metrics/rules.yaml}"
fi
exec "$@"

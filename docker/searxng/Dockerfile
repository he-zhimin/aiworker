# Custom SearXNG image for aiworker.
#
# Bakes our settings.yml into /etc/searxng/settings.yml so the sidecar works
# out of the box with no host bind-mount. The upstream image ships JSON output
# disabled and the Limiter plugin enabled — both silently break aiworker's
# SearXNGSearchProvider, so this override is required.
# Overridable upstream base image. Pin a concrete release tag (or digest) in
# `.env` via SEARXNG_IMAGE for reproducible builds; `latest` is only the
# convenient default for local/dev use.
ARG SEARXNG_IMAGE=searxng/searxng:latest
FROM ${SEARXNG_IMAGE}

COPY settings.yml /etc/searxng/settings.yml

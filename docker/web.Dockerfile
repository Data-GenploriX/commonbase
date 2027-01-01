# Production web image for commonbase: unprivileged nginx serving the built
# SPA and reverse-proxying /api/ and /actuator/ to the backend service.
#
# Build from the repository root after producing web/dist:
#   docker build -f docker/web.Dockerfile -t commonbase-web:local .
#
# Base image is pinned to the same tag and digest inspected for this release.
# 1.31.7-alpine is nginx 1.31.7 on Alpine 3.24 (supported lines).
FROM nginxinc/nginx-unprivileged:1.31.7-alpine@sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e

ARG VERSION=0.1.0-SNAPSHOT
ARG REVISION=unknown

LABEL org.opencontainers.image.title="commonbase-web" \
      org.opencontainers.image.description="commonbase web UI and reverse proxy (nginx)" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}" \
      org.opencontainers.image.source="https://github.com/Data-GenploriX/commonbase" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.base.name="docker.io/nginxinc/nginx-unprivileged:1.31.7-alpine" \
      org.opencontainers.image.base.digest="sha256:b5047b9b76845eac124358373c6852377c52e4b05834a47647e955dd91cb8f1e"

# The published 1.31.7-alpine image was built with older Alpine 3.24 packages.
# Apply current Alpine 3.24 repository security fixes at build time; the base
# image digest and nginx version stay pinned. Build-time root is needed only
# for apk; the runtime user is restored to the unprivileged uid/gid 101 below.
USER root
RUN apk upgrade --no-cache
USER 101:101

# nginx-unprivileged runs as uid/gid 101; keep all copied content readable by
# that user and never switch to root at runtime.
COPY --chown=101:101 web/dist/ /usr/share/nginx/html/
COPY --chown=101:101 docker/nginx.conf /etc/nginx/conf.d/default.conf
# Project license and consolidated third-party notices are served as static
# files under /licenses/ (outside /api and /healthz; SPA fallback unaffected).
COPY --chown=101:101 LICENSE THIRD-PARTY-NOTICES.md /usr/share/nginx/html/licenses/

USER 101:101

EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=5 \
    CMD curl -fsS http://127.0.0.1:8080/healthz || exit 1

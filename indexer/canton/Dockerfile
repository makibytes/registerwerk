# Canton open-source sandbox for local development: one participant and one synchronizer in a single
# JVM with in-memory storage. Canton 3.x images are not published on Docker Hub (the `digitalasset/
# canton-open-source` repository there stops at 2.x), so the pinned release archive is fetched from
# GitHub and checked against its SHA-256.
FROM eclipse-temurin:21-jre

ARG CANTON_VERSION=3.7.5
ARG CANTON_SHA256=85309879687028073fa44b8748e44d4539b272ec58924d0c49548efc3c02447e

# Downloaded and unpacked in one layer (ADD of a URL kept the 318 MB archive in the image, and Docker's
# classic builder, which Testcontainers uses, stalled on it).
RUN set -eu; \
    curl -fsSL --retry 5 --retry-all-errors -o /tmp/canton.tar.gz \
      "https://github.com/digital-asset/canton/releases/download/v${CANTON_VERSION}/canton-open-source-${CANTON_VERSION}.tar.gz"; \
    echo "${CANTON_SHA256}  /tmp/canton.tar.gz" | sha256sum --check --strict; \
    mkdir -p /opt/canton; \
    tar -xzf /tmp/canton.tar.gz --strip-components=1 -C /opt/canton; \
    rm /tmp/canton.tar.gz \
 && useradd --system --home-dir /opt/canton --shell /usr/sbin/nologin canton \
 && mkdir -p /opt/canton/log /opt/canton/.ammonite /dars \
 && chown -R canton:canton /opt/canton/log /opt/canton/.ammonite

COPY config/sandbox.conf /opt/canton/config/registerwerk-sandbox.conf
COPY docker-entrypoint.sh /usr/local/bin/docker-entrypoint.sh
RUN chmod 755 /usr/local/bin/docker-entrypoint.sh

USER canton
WORKDIR /opt/canton
EXPOSE 5001 5002 5013
ENTRYPOINT ["/usr/local/bin/docker-entrypoint.sh"]

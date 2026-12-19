# Documentation server — builds the MkDocs site once at image-build time and serves the static
# output with nginx.
#
# This replaces `mkdocs serve` against a bind mount, which was the single largest source of idle
# CPU on the demo host. MkDocs' livereload uses watchdog's PollingObserver (deliberately, so it
# works across Docker and network mounts), which re-stats the ENTIRE docs_dir tree twice a second
# for the life of the container — and it does so regardless of `exclude_docs`, because exclusions
# only affect what is rendered, not what is watched. Building once removes the watcher, the
# rebuild loop, and the bind mount together; the running container is then plain static nginx.
#
# Pinned: the mkdocs-static-i18n plugin's nav_translations and Material language-switcher
# integration are version-sensitive, and an unpinned rebuild silently changing the switcher's
# behaviour is exactly the kind of drift a docs image should not have.
#
# Build context is the repo root, because mkdocs.yml lives there and docs/hooks.py is referenced
# from it as `docs/hooks.py`.

FROM node:26.15.1-alpine AS docs-assets
WORKDIR /assets
COPY docs/package.json docs/package-lock.json ./
RUN npm ci --omit=dev

FROM squidfunk/mkdocs-material:9.8.3 AS build
RUN pip install --no-cache-dir "mkdocs-static-i18n[material]==1.3.1"
WORKDIR /docs
COPY mkdocs.yml ./
COPY docs/ ./docs/
# Material otherwise downloads Mermaid from unpkg at runtime. The docs CSP correctly disallows
# third-party scripts, so provide the pinned renderer locally before Material's bundle starts.
COPY --from=docs-assets /assets/node_modules/mermaid/dist/mermaid.min.js \
  ./docs/assets/vendor/mermaid-12.4.1.min.js

# hooks.py substitutes {{ backend_url }} into pages. This used to be read from the environment at
# serve time; now that the site is prebuilt it is necessarily a build-time value. Override with
# `--build-arg BACKEND_URL=...` (compose passes it through, see docker-compose.yml).
ARG BACKEND_URL=http://localhost:48080
ENV BACKEND_URL=${BACKEND_URL}
ARG DOCS_SITE_URL=http://localhost:48003/
ENV DOCS_SITE_URL=${DOCS_SITE_URL}

# Registerwerk CI cannot read the private sibling repository. Its workflow opts into explicit
# placeholder pages; normal builds fail if the canonical Chaincache submodule is not initialized.
ARG ALLOW_MISSING_CHAINCACHE_DOCS=0
ENV ALLOW_MISSING_CHAINCACHE_DOCS=${ALLOW_MISSING_CHAINCACHE_DOCS}

# --strict so a broken link fails the image build rather than shipping quietly.
RUN python docs/prepare_chaincache_docs.py \
    && mkdocs build --strict \
    && for locale in de es fr it; do \
         cp site/sitemap.xml "site/${locale}/sitemap.xml"; \
         cp site/sitemap.xml.gz "site/${locale}/sitemap.xml.gz"; \
       done

FROM nginx:1.30.9-alpine
# The pinned nginx tag can lag patched Alpine packages (libxml2 among them), so upgrade the small runtime layer
# during the build, as the portal images do.
RUN apk upgrade --no-cache
RUN sed -i 's/^worker_processes.*/worker_processes 2;/' /etc/nginx/nginx.conf
COPY --from=build /docs/site /usr/share/nginx/html
COPY docs/nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
HEALTHCHECK --interval=30s --timeout=5s --retries=3 --start-period=10s \
    CMD wget -q -O- http://127.0.0.1/healthz >/dev/null || exit 1

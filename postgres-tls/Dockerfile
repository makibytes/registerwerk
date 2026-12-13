# syntax=docker/dockerfile:1
#
# One-shot certificate job for docker-compose.pgtls.yml. Same base as the database, plus the openssl CLI.
FROM postgres:18.6-alpine
RUN apk add --no-cache openssl
COPY make-certs.sh /usr/local/bin/make-certs.sh
ENTRYPOINT ["sh", "/usr/local/bin/make-certs.sh"]

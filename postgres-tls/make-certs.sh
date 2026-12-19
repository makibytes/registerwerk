#!/bin/sh
# Writes a private CA and a server certificate for the compose PostgreSQL into $1 (default /pg-tls), once.
# Demo-grade: the CA key is thrown away, so renewing means deleting the volume.
set -eu
cd "${1:-/pg-tls}"
if [ -f server.crt ] && [ -f ca.crt ]; then
  exit 0
fi
umask 077
openssl req -x509 -newkey ec -pkeyopt ec_paramgen_curve:P-384 -noenc -days 825 \
  -subj "/CN=registerwerk-compose-postgres-ca" -keyout ca.key -out ca.crt
openssl req -newkey ec -pkeyopt ec_paramgen_curve:P-256 -noenc -subj "/CN=postgres" -keyout server.key -out server.csr
printf 'subjectAltName=DNS:postgres,DNS:localhost\nextendedKeyUsage=serverAuth\n' > server.ext
openssl x509 -req -in server.csr -CA ca.crt -CAkey ca.key -CAcreateserial -days 825 -extfile server.ext -out server.crt
rm -f ca.key ca.srl server.csr server.ext
# 70 is the postgres user of the alpine image; the server refuses a key that others can read.
chown 70:70 server.key server.crt
chmod 0600 server.key
chmod 0644 ca.crt server.crt

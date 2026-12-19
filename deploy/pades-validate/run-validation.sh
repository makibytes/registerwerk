#!/bin/sh
# Inside the throwaway drill image: sample PDFs signed by the backend's PadesDocumentSigner, then EU DSS validates them.
# /src is the repository (read-only), /root/.m2 the caller's Maven repository (backend build only; DSS is resolved into
# a repository inside the container and disappears with it).
set -eu

mkdir -p /work /samples /validator
(cd /src/backend && tar --exclude=./target -cf - .) | tar -C /work -xf -
cd /work
# MAVEN_OFFLINE=1 (set by the caller) builds the backend from the mounted repository only.
./mvnw -B -ntp ${MAVEN_OFFLINE:+-o} test \
  -Dtest=PadesSampleDrill -Dsurefire.failIfNoSpecifiedTests=false \
  -Djacoco.skip=true -Dskip.jacoco.check=true \
  -Dregisterwerk.pades.samples=/samples
report=$(ls target/surefire-reports/TEST-*PadesSampleDrill.xml)
if ! grep -q 'skipped="0"' "$report" || grep -q 'tests="0"' "$report"; then
  echo "PadesSampleDrill did not run" >&2
  exit 1
fi

cp /src/deploy/pades-validate/pom.xml /src/deploy/pades-validate/Validate.java /validator/
cp -r /work/.mvn /work/mvnw /validator/
cd /validator
./mvnw -B -ntp -q -Dmaven.repo.local=/tmp/dss-repository \
  org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies -DoutputDirectory=lib -DincludeScope=runtime
echo "validator: EU DSS $(ls lib | sed -n 's/^dss-pades-\([0-9.]*\)\.jar$/\1/p')"
java -cp 'lib/*' Validate.java /samples

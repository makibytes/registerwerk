#!/bin/sh
# Inside the throwaway drill image: a fresh kryoptic token, then Pkcs11TokenDrill against it.
# /src is the repository (read-only), /root/.m2 the Maven repository of the caller.
set -eu

MODULE=/usr/lib64/pkcs11/libkryoptic_pkcs11.so
LABEL=registerwerk-drill
SO_PIN=drill-so-pin-1234
USER_PIN=drill-user-pin-5678

export KRYOPTIC_CONF=/tmp/kryoptic/token.conf
mkdir -p /tmp/kryoptic
printf '[[slots]]\nslot = 42\ndbtype = "sqlite"\ndbargs = "/tmp/kryoptic/token.sql"\n' > "$KRYOPTIC_CONF"
pkcs11-tool --module "$MODULE" --slot 42 --init-token --label "$LABEL" --so-pin "$SO_PIN" >/dev/null
pkcs11-tool --module "$MODULE" --slot 42 --login --login-type so --so-pin "$SO_PIN" --init-pin --pin "$USER_PIN" >/dev/null
echo "drill token: $(rpm -q kryoptic openssl-libs java-25-openjdk-devel | tr '\n' ' ')"

mkdir -p /work
(cd /src/backend && tar --exclude=./target -cf - .) | tar -C /work -xf -
cd /work
export JAVA_HOME=/usr/lib/jvm/java-25-openjdk
# MAVEN_OFFLINE=1 (set by the caller) builds from the mounted repository only.
./mvnw -B -ntp ${MAVEN_OFFLINE:+-o} verify \
  -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
  -Dit.test=Pkcs11TokenDrill \
  -Djacoco.skip=true -Dskip.jacoco.check=true \
  -Dregisterwerk.pkcs11.drill.module="$MODULE" \
  -Dregisterwerk.pkcs11.drill.token="$LABEL" \
  -Dregisterwerk.pkcs11.drill.pin="$USER_PIN"

# A drill that was skipped (no token found by the test) is a failure, not a pass.
report=$(ls target/failsafe-reports/TEST-*Pkcs11TokenDrill.xml)
grep -o 'tests="[0-9]*" errors="[0-9]*" skipped="[0-9]*" failures="[0-9]*"' "$report" | head -1
if ! grep -q 'skipped="0"' "$report" || grep -q 'tests="0"' "$report"; then
  echo "Pkcs11TokenDrill did not run all of its tests" >&2
  exit 1
fi

# Throwaway image for the crypto-agility PKCS#11 drill (scripts/pkcs11-pq-drill.sh). It holds a PKCS#11 3.2 soft token
# (kryoptic on OpenSSL 3.5: ML-DSA, SLH-DSA, ML-KEM, EdDSA, ECDSA) and a JDK 25, and runs Pkcs11TokenDrill against the
# token. Never part of a deployment; the drill script removes the image afterwards.
FROM fedora:44@sha256:15da97ed9aa94dd3d92c3925eb89520f6c80e07ea7ee24cba848d1f8b6912b3e

RUN dnf -y install --setopt=install_weak_deps=False kryoptic opensc p11-kit-devel java-25-openjdk-devel tar \
    && dnf clean all
COPY run-drill.sh /usr/local/bin/run-drill.sh
RUN chmod 0755 /usr/local/bin/run-drill.sh

ENTRYPOINT ["/usr/local/bin/run-drill.sh"]

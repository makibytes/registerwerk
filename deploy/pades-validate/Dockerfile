# Throwaway image for the crypto-agility PAdES drill (scripts/pades-validation-drill.sh): a JDK 25 that writes signed
# sample PDFs with the backend's own signer and validates them with EU DSS. Never part of a deployment; the drill script
# removes the image afterwards.
FROM eclipse-temurin:25-jdk@sha256:eb239215d8ac266fa3bee3a79b24274dcfb53ce7e762d24d2147685435b1aaec

COPY run-validation.sh /usr/local/bin/run-validation.sh
RUN chmod 0755 /usr/local/bin/run-validation.sh

ENTRYPOINT ["/usr/local/bin/run-validation.sh"]

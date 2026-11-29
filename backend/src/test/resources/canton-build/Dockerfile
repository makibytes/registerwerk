# Throwaway image for CantonSandboxIT: builds the registry DAR from daml/ with the pinned dpm and the SDK
# daml.yaml names. damlc is built for x86-64 only.
FROM --platform=linux/amd64 eclipse-temurin:21-jdk-noble
ADD https://github.com/digital-asset/dpm/releases/download/1.1.3/dpm-1.1.3-linux-amd64.tar.gz /tmp/dpm.tar.gz
RUN set -eu; \
    echo "a0fee4ca05ad239d30fba2636b8857554f8046e0840a7d9369f547d9eb1a937c  /tmp/dpm.tar.gz" | sha256sum --check --strict; \
    tar -xzf /tmp/dpm.tar.gz -C /usr/local/bin dpm; chmod 755 /usr/local/bin/dpm; rm /tmp/dpm.tar.gz
WORKDIR /daml
CMD ["sleep", "infinity"]

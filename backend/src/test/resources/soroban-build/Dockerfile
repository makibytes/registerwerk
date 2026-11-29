# Throwaway image for StellarQuickstartIT: builds contracts/soroban with the toolchain rust-toolchain.toml pins
# and the pinned stellar CLI (same release and digests as .github/actions/setup-stellar-cli).
FROM rust:1.100.0-slim-trixie
RUN set -eu; \
    apt-get update; apt-get install -y --no-install-recommends ca-certificates curl libdbus-1-3 libudev1; \
    case "$(uname -m)" in \
      aarch64) arch=aarch64; sha=145785bb4bfd9711a7af1b4cf13a38ae31034421401a5fed061be35baf01373a ;; \
      x86_64) arch=x86_64; sha=48c70074020e09af0a3ebbd2bf62d53c9aec47935e49a112d3cd90fb4e37658f ;; \
      *) echo "unsupported architecture $(uname -m)" >&2; exit 1 ;; \
    esac; \
    curl -fsSL --retry 5 --retry-all-errors -o /tmp/cli.tar.gz \
      "https://github.com/stellar/stellar-cli/releases/download/v30.0.1/stellar-cli-30.0.1-$arch-unknown-linux-gnu.tar.gz"; \
    echo "$sha  /tmp/cli.tar.gz" | sha256sum --check --strict; \
    tar -xzf /tmp/cli.tar.gz -C /usr/local/bin; rm /tmp/cli.tar.gz
WORKDIR /work
CMD ["sleep", "infinity"]

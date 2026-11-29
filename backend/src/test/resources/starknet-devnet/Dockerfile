# Throwaway image for StarknetDevnetIT: the pinned Cairo tools that build contracts/cairo and declare its
# classes on starknet-devnet. Official release archives, checked against their SHA-256. To bump: take the
# digests from the GitHub releases (gh api repos/<owner>/<repo>/releases/tags/<tag> --jq '.assets[]').
FROM debian:trixie-slim
RUN set -eu; \
    apt-get update; apt-get install -y --no-install-recommends ca-certificates curl; \
    case "$(uname -m)" in \
      aarch64) arch=aarch64; \
        scarb_sha=9628440b4c8e23b7dd8909dcb82e657f41a4d0dbc2e665c7ae958ebf935ac8b9; \
        snfoundry_sha=4d1abf9444c4fc9f4f6f151543b3c58a22bfc3e0cbe3436b719232dd4e1c8f33; \
        usc_sha=5ede19df36ef0d6ebf7d8fdaf9e2fa9e1593f7665a998609bfacee0cc6a11644 ;; \
      x86_64) arch=x86_64; \
        scarb_sha=f843978ef990c7a5cdee52a7914846d002c303fc910a0deaf6f99fba07cdc9c9; \
        snfoundry_sha=fcc34cdaa18d3c8898d6413463bac9b8df012200052eea1ec62600dcf930d994; \
        usc_sha=6a3a0bd3819bf92536c627c74122b211a48fe11432350d75a235572c61e111a2 ;; \
      *) echo "unsupported architecture $(uname -m)" >&2; exit 1 ;; \
    esac; \
    fetch() { curl -fsSL --retry 5 --retry-all-errors -o "/tmp/$1.tar.gz" "$2"; \
              echo "$3  /tmp/$1.tar.gz" | sha256sum --check --strict; \
              mkdir -p "/opt/$1"; tar -xzf "/tmp/$1.tar.gz" -C "/opt/$1" --strip-components=1; rm "/tmp/$1.tar.gz"; }; \
    fetch scarb "https://github.com/software-mansion/scarb/releases/download/v2.22.0/scarb-v2.22.0-$arch-unknown-linux-gnu.tar.gz" "$scarb_sha"; \
    fetch snfoundry "https://github.com/foundry-rs/starknet-foundry/releases/download/v0.65.0/starknet-foundry-v0.65.0-$arch-unknown-linux-gnu.tar.gz" "$snfoundry_sha"; \
    fetch usc "https://github.com/software-mansion/universal-sierra-compiler/releases/download/v2.11.0/universal-sierra-compiler-v2.11.0-$arch-unknown-linux-gnu.tar.gz" "$usc_sha"
ENV PATH="/opt/scarb/bin:/opt/snfoundry/bin:/opt/usc/bin:${PATH}"
WORKDIR /work
CMD ["sleep", "infinity"]

# Canton sandbox

Local development node for Registerwerk's Canton integration: one participant and one synchronizer in a
single JVM (Canton's built-in `sandbox`), in-memory storage, Canton 3.7.5.

**This is for development only.** In production, operators provision their own participant
(on-premises or cloud-hosted) and supply its Ledger API URL via environment variables.

## Usage

```bash
cd daml && dpm install package && dpm build   # builds .daml/dist/registerwerk-registry-1.0.0.dar (see daml/README.md)
cd ../indexer/canton
docker compose up -d --build               # builds the image from the pinned Canton release, ~20 s to healthy
docker compose logs -f
docker compose down
```

The Ledger API is on `localhost:5001` (gRPC), the Admin API on `localhost:5002` and the JSON Ledger API on
`localhost:5013` (`/livez`, `/readyz`, `/v2/packages`). Set `CANTON_DEVNET_LEDGER_URL=grpc://localhost:5001`
(from a compose container: `grpc://host.docker.internal:5001`) and leave `CANTON_DEVNET_SYNCHRONIZER` blank.
Then enable the `CANTON_DEVNET` chain and register a Canton wallet under Wallets.

## What this runs

The image is built from the Canton release archive on GitHub, checked against a pinned SHA-256 (the
`digitalasset/canton-open-source` repository on Docker Hub only holds Canton 2.x). To change the Canton
version, change `CANTON_VERSION` **and** `CANTON_SHA256` in `Dockerfile`.

- State is lost when the container stops.
- If `daml/.daml/dist/registerwerk-registry-1.0.0.dar` exists, it is uploaded at start-up, so the backend can
  address the templates by package name (`#registerwerk-registry`); the CIP-0056 interface packages are part
  of it. Without it the entrypoint only prints a hint.
- `config/sandbox.conf` binds the APIs to `0.0.0.0`; the ports are set in `docker-entrypoint.sh`.

## A participant of your own

1. Upload `registerwerk-registry-1.0.0.dar` to the participant.
2. Set `CANTON_DEVNET_LEDGER_URL` (or the mainnet variables) to its Ledger API, and the token of
   `CANTON_USER_ID` if the participant requires authentication. The user needs `CanReadAsAnyParty`
   (indexer) and act-as rights on the registry party.
3. Skip this docker compose. See `docs/blockchains/canton.md`.

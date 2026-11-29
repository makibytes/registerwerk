# Local Stellar network

A self-contained Stellar network (`stellar/quickstart --local`) with Stellar RPC at
`http://localhost:8000/rpc` and a faucet at `http://localhost:8000/friendbot?addr=<G-address>`.

**Development only.** In production, point the chain's RPC URL at a Stellar RPC provider.

## Usage

```bash
docker compose up -d
docker compose ps        # wait for "healthy" (about a minute)
docker compose down
```

## Pointing Registerwerk at it

Stellar RPC URLs live in the `chain_config` table (Operator Portal → Network Nodes), not in environment
variables:

1. Edit `STELLAR_TESTNET` and set the RPC URL to `http://localhost:8000/rpc` (backend on the host) or
   `http://stellar:8000/rpc` (backend in the same Docker network).
2. Enable the chain.
3. Upload the contract code and set the WASM hashes, as described in
   [`docs/blockchains/starknet-stellar.md`](../../docs/blockchains/starknet-stellar.md).

A local network is not the public network, so the chain must be marked **testnet**.

## Indexing

`StellarTransferSyncService` reads each token contract's events with `getEvents` every 30 seconds and books
`transfer` (including forced transfers and recoveries), `mint` and `burn`. Stellar RPC keeps events only for
a retention window of a few days: if the indexer falls behind it, it stops with an error instead of skipping
the gap.

The end-to-end test `StellarQuickstartIT` (`STELLAR_QUICKSTART_IT=true`) runs this whole path in throwaway
containers.

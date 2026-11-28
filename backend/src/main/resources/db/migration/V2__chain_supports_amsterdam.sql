-- Registerwerk's EVM contracts are compiled and gas-budgeted for the Glamsterdam (Amsterdam) EVM only
-- (EIP-7954 64 KiB contracts, EIP-8037/8038 gas). A chain may receive deployments only once an operator
-- has confirmed that it runs those rules. Sepolia activated Glamsterdam on 2026-10-06 (the demo stack's
-- anvil also runs as 11155111 with --hardfork amsterdam); no other seeded chain has activated it.
ALTER TABLE chain_config
    ADD COLUMN supports_amsterdam BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE chain_config
   SET supports_amsterdam = TRUE
 WHERE chain_type = 'EVM'
   AND chain_id = 11155111;

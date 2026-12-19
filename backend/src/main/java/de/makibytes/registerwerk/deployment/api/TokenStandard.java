package de.makibytes.registerwerk.deployment.api;

public enum TokenStandard {
    // ── Existing standards ────────────────────────────────────────────────
    ERC20,
    ERC721,
    ERC1155,
    ERC3643,           // T-REX regulated security token
    CONF_ERC20,        // ERC-7984 confidential fungible token (Zama fhEVM)
    CONF_ERC3643,      // Confidential regulated security token (Zama fhEVM + T-REX)
    SPL,               // Solana Program Library token (classic)
    SPL_2022,          // Solana Token-2022 / Token Extensions (no extensions configured)
    STARKNET_ERC20,    // Cairo ERC-20 on Starknet (deployed via UDC, STARK ECDSA signed)
    SOROBAN_RWA,     // Soroban RWA token on Stellar (contracts/soroban, Stellar RPC)
    CANTON_TOKEN,      // CIP-0056 token of Registerwerk's Daml registry (daml/)

    // ── Securities-grade additions ────────────────────────────────────────
    // EVM (Ethereum, Polygon, Base, Arbitrum, Avalanche, Optimism)
    ERC3525,           // Semi-fungible token — slot+value; purpose-built for bonds and fund shares
    ERC4626,           // Tokenized vault (sync) — money-market / bond funds with NAV strikes
    ERC7540,           // Tokenized vault (async) — institutional T+1 settlement via request/claim

    // Starknet
    STARKNET_ERC3525,  // Cairo semi-fungible token (Carbonable-derived), slot+value on Starknet

    // Canton — Registerwerk's Daml bond lifecycle templates; positions are CIP-0056 holdings
    DAML_BOND_FIXED,
    DAML_BOND_FLOATING,
    DAML_BOND_ZERO,

    // Solana — Token-2022 extension presets
    SPL_2022_BOND,         // Token-2022 + interest-bearing, frozen by default, pausable, permanent delegate
    SPL_2022_CONFIDENTIAL  // Token-2022 + confidential transfers, frozen by default, pausable, permanent delegate
}

# Third-party notices and licence exceptions

Registerwerk is licensed under the [MIT licence](LICENSE), with the exceptions below. This file records what
the repository contains and depends on; it is not legal advice.

## 1. GPL-3.0 parts of the smart contracts

The ERC-3643 (T-REX) and ONCHAINID reference implementations are licensed under the GNU General Public
License, version 3 ([full text](LICENSES/GPL-3.0.txt)). Registerwerk's contracts that build on them are
**GPL-3.0**, as their `SPDX-License-Identifier` headers say:

| File under `contracts/` | What it is |
|---|---|
| `src/tokens/EwpgERC3643.sol` | ERC-3643 security token |
| `src/factory/EwpgTREXFactory.sol` | ERC-3643 suite factory |
| `src/compliance/EwpgModularCompliance.sol` | ERC-3643 compliance module |
| `src/confidential/ConfidentialERC3643.sol` | confidential token bound to the ERC-3643 identity registry |
| `src/documents/EwpgDocumentStore.sol` | document store |
| `src/interfaces/IERC3643Suite.sol` | suite interfaces |
| `script/DeployTrexFactory.s.sol` | deployment script |
| `test/tokens/EwpgERC3643Test.t.sol` | test |
| `test/tokens/EwpgERC3643ForcedApproveTest.t.sol` | test |
| `test/tokens/EwpgTrexClaimIssuerBindingTest.t.sol` | test |
| `test/tokens/EwpgTrexSuiteOwnershipTest.t.sol` | test |

### MIT files whose compiled output includes GPL-3.0 code

The source of the following files is MIT. They import GPL-3.0 code (T-REX, ONCHAINID, account-abstraction or
one of the files above), directly or through another file. **Treat their compiled output as part of a GPL-3.0
combined work** when you distribute it.

- `src/examples/EwpgBondDesk.sol`
- `src/factory/EwpgConfidentialFactory.sol`
- `script/DeployClaimIssuer.s.sol`, `DeployConfidentialFactory.s.sol`, `DeployEwpgTrexBond.s.sol`,
  `DeployExampleDapps.s.sol`, `DeployLocalTrexDemo.s.sol`
- tests: `test/compliance/EwpgComplianceModule.t.sol`, `test/documents/EwpgDocumentStoreTest.t.sol`,
  `test/ecosystem/ClaimIssuerBackendFormat.t.sol`, `test/ecosystem/DeployClaimIssuer.t.sol`,
  `test/ecosystem/EwpgPaymaster.t.sol`, `test/examples/EwpgBondDesk.t.sol`,
  `test/factory/EwpgConfidentialFactoryTest.t.sol`, `test/helpers/TrexSuiteDeployer.sol`,
  `test/lending/EwpgRepoMarketTrexCollateral.t.sol`, `test/tokens/ConfidentialERC3643Test.t.sol`,
  `test/ecosystem/RegistryClaimIssuer.t.sol`, `test/accounts/RegistryAccount.t.sol`,
  `test/accounts/RegistryAccountSlhDsa.t.sol`, `test/accounts/HandOverToRegistryAccount.t.sol`

The backend, the two web portals and the relayer contain no compiled GPL-3.0 code: they talk to deployed
contracts through their interfaces. The demo contract deployer image (`contracts/Dockerfile.demo`) compiles
and carries the GPL-3.0 contracts.

### Modifications to T-REX

`contracts/lib/erc3643` is an unmodified Git submodule (tag `4.2.0-beta1`). At build time
`contracts/tools/prepare-trex.mjs` writes a **modified copy** to `contracts/.trex/`: it relaxes
`pragma solidity 0.8.30;` to `^0.8.30` and applies the security fix for
[ERC-3643 issue 101](https://github.com/ERC-3643/ERC-3643/issues/101). The script is the complete record of
the changes, and the modified copy remains GPL-3.0.

## 2. Contract libraries

| Library | Licence | Used by |
|---|---|---|
| [ERC-3643](https://github.com/ERC-3643/ERC-3643) 4.2.0-beta1 | GPL-3.0 | contracts, deployer image |
| [ONCHAINID](https://github.com/onchain-id/solidity) 2.2.2-beta3 | GPL-3.0 | contracts, deployer image |
| [account-abstraction](https://github.com/eth-infinitism/account-abstraction) v0.9.0 | GPL-3.0 (parts MIT) | tests only (`EwpgPaymaster`, `RegistryAccount`) |
| [OpenZeppelin Contracts](https://github.com/OpenZeppelin/openzeppelin-contracts) and Contracts Upgradeable | MIT | contracts |
| [OpenZeppelin Confidential Contracts](https://github.com/OpenZeppelin/openzeppelin-confidential-contracts) | MIT | confidential tokens |
| [forge-std](https://github.com/foundry-rs/forge-std) | MIT or Apache-2.0 | contract tests and scripts |
| `@fhevm/solidity` | BSD-3-Clause-Clear | confidential tokens |
| `encrypted-types` | MIT | confidential tokens |
| [OpenZeppelin Cairo Contracts](https://github.com/OpenZeppelin/cairo-contracts) | MIT | Starknet contracts |
| [OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts) | MIT | Soroban contracts |

## 3. Zama: patents are not licensed

`@fhevm/solidity`, `@fhevm/sdk` and `@zama-fhe/sdk` (used by the confidential token contracts, both portals
and the relayer) are under the **BSD-3-Clause-Clear** licence. Its text states that **no patent rights are
granted**. Zama [describes](https://www.zama.ai/post/open-source) a separate patent licence for commercial
use. Registerwerk's MIT licence cannot and does not grant it. Check Zama's current terms before you use the
confidential token features commercially.

## 4. Test vectors and vendored binaries

`contracts/test/vectors/slh-dsa-sha2-128s-acvp.json` is derived from the FIPS 205 verification cases of the
[NIST ACVP-Server](https://github.com/usnistgov/ACVP-Server) (source: National Institute of Standards and
Technology), reduced and reformatted. NIST's notice is kept beside it in `NIST-ACVP-NOTICE.txt`.


`daml/dars/splice-api-token-*.dar` are the Canton Network Token Standard (CIP-0056) interface packages from
[Splice](https://github.com/digital-asset/decentralized-canton-sync) `v0.10.4`, copied unchanged and licensed
under Apache-2.0 by Digital Asset. `daml/dars/SHA256SUMS` pins them.

## 5. Package dependencies

Packages are downloaded at build time and are not part of this repository. Each keeps its own licence; if you
distribute built artifacts (jar, images, bundles), you distribute them too and must meet their terms.
Last audit: December 2026, from the committed lockfiles.

| Part | Result |
|---|---|
| Backend (Maven, compile and runtime scope, 373 artifacts) | mostly Apache-2.0, MIT and BSD. No artifact is available **only** under GPL, LGPL or AGPL |
| Web portals, relayer, docs and tooling (npm, runtime) | permissive, apart from the entries below |
| Soroban contracts (Cargo) | every crate offers MIT, Apache-2.0, BSD, Zlib or Unlicense |

Entries that need attention when you redistribute:

- **Weak copyleft, used unmodified.** AspectJ Weaver (EPL-2.0); Logback (EPL-2.0 or LGPL-2.1, used under
  EPL-2.0); JNR-POSIX (EPL-2.0, GPL-2.0 or LGPL-2.1, used under EPL-2.0); the ConnId framework (CDDL-1.0);
  the Jakarta and `javax.annotation` APIs (EPL-2.0 or CDDL-1.0, or GPL-2.0 with the Classpath Exception);
  `elkjs` (EPL-2.0, [source](https://github.com/kieler/elkjs)), which is part of the Mermaid bundle served by
  the documentation site.
- **Dual-licensed, used under Apache-2.0.** JNA, jffi and Eclipse Vert.x.
- **No licence field in the package metadata.** `khroma` (MIT, per its `license` file) and
  `@graphprotocol/graph-ts` (MIT or Apache-2.0, per its repository).
- **Development tooling only.** The subgraph build tools include LGPL-3.0 `web3-*` packages. They are not
  shipped.
- **Fonts and icons** in the portals come from npm packages and keep their own licences (SIL Open Font
  License 1.1, Apache-2.0).

Container images referenced by the Compose files and Helm charts (PostgreSQL, Kong, nginx, Anvil and others)
are pulled from their publishers and carry their own licences.

### Regenerate the reports

```bash
# npm: checks every committed lockfile and fails on a runtime licence outside the allow list
node scripts/check-dependency-licenses.mjs

# Maven: writes backend/target/generated-sources/license/THIRD-PARTY.txt
cd backend && ./mvnw org.codehaus.mojo:license-maven-plugin:2.7.0:add-third-party \
  -Dlicense.includedScopes=compile,runtime -Dlicense.excludedScopes=test,provided

# Cargo
cd contracts/soroban && cargo metadata --format-version 1 --locked
```

## 6. Contributor consent

Before the project was licensed, one commit was written by a contributor other than the copyright holder
(`c9d01c82`, 2026-07-09, an accessibility change in the portals). That contributor agreed to the relicensing of
their work under the MIT licence on 2026-12-03. Contributions made after the licence was added follow
[CONTRIBUTING.md](CONTRIBUTING.md).

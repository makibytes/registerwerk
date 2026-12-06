---
title: Licensing
description: Which parts of Registerwerk are MIT, which are GPL-3.0, and what the MIT licence cannot grant.
---

# Licensing

Registerwerk is licensed under the
[MIT licence](https://github.com/makibytes/registerwerk/blob/main/LICENSE),
Copyright (c) 2026 makibytes, with the exceptions below. The authoritative file list is
[THIRD-PARTY-NOTICES.md](https://github.com/makibytes/registerwerk/blob/main/THIRD-PARTY-NOTICES.md). This page
is a summary and not legal advice.

## GPL-3.0 smart contracts

The reference implementations of [ERC-3643](../token-standards/erc3643.md) (T-REX) and ONCHAINID are licensed
under GPL-3.0. Registerwerk's contracts that build on them are **GPL-3.0** too: the ERC-3643 token, its factory
and compliance module, the confidential ERC-3643 token, the document store, a deployment script and their tests.
Each carries the licence in its `SPDX-License-Identifier` header.

!!! warning "Compiled output"
    A few contracts whose own source is MIT, such as the bond-desk example dApp and the confidential token
    factory, import GPL-3.0 code. Treat their compiled output as part of a GPL-3.0 combined work when you
    distribute it. The demo contract deployer image contains such output.

The backend, the portals and the relayer contain no compiled GPL-3.0 code. They talk to deployed contracts
through their interfaces.

## Zama: no patent licence

!!! danger "Confidential tokens and commercial use"
    The Zama libraries behind the [confidential tokens](../token-standards/confidential.md) are under the
    BSD-3-Clause-Clear licence, which states that **no patent rights are granted**. Zama
    [describes](https://www.zama.ai/post/open-source) a separate patent licence for commercial use.
    Registerwerk's MIT licence does not and cannot grant it. Check Zama's current terms before commercial use.

## Dependencies

Dependencies are downloaded at build time and keep their own licences. If you distribute built artifacts, you
distribute them too. The notices record the last audit: no runtime dependency is available only under GPL, LGPL
or AGPL, and they list the weak-copyleft components (EPL, CDDL). The commands to repeat the audit are in the
notices and in the [release checklist](releasing.md).

## Contributions

Contributions are accepted under the licence of the file they change. See
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md).

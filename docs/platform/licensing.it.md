---
title: Licenze
description: Quali parti di Registerwerk sono sotto licenza MIT, quali sotto GPL-3.0 e che cosa la licenza MIT non può concedere.
---

# Licenze { #licensing }

Registerwerk è distribuito con
[licenza MIT](https://github.com/makibytes/registerwerk/blob/main/LICENSE),
Copyright (c) 2026 makibytes, con le eccezioni seguenti. L'elenco dei file che fa fede è in
[THIRD-PARTY-NOTICES.md](https://github.com/makibytes/registerwerk/blob/main/THIRD-PARTY-NOTICES.md). Questa pagina è una sintesi e non
costituisce consulenza legale.

## Smart contract sotto GPL-3.0 { #gpl-30-smart-contracts }

Le implementazioni di riferimento di [ERC-3643](../token-standards/erc3643.md) (T-REX) e ONCHAINID sono sotto
GPL-3.0. Anche i contratti di Registerwerk che si basano su di esse sono **GPL-3.0**: il token ERC-3643, la sua
factory e il suo modulo di conformità, il token ERC-3643 confidenziale, l'archivio dei documenti, uno script di
deployment e i relativi test. Ogni file lo indica nell'intestazione `SPDX-License-Identifier`.

!!! warning "Codice compilato"
    Alcuni contratti il cui codice sorgente è MIT, come la dApp di esempio Bond Desk e la factory dei token
    confidenziali, importano codice GPL-3.0. Quando ne distribuisci il codice compilato, trattalo come parte di
    un'opera combinata sotto GPL-3.0. L'immagine del deployer dei contratti della demo ne contiene.

Il backend, i portali e il relayer non contengono codice GPL-3.0 compilato. Comunicano con i contratti
distribuiti attraverso le loro interfacce.

## Zama: nessuna licenza sui brevetti { #zama-no-patent-licence }

!!! danger "Token confidenziali e uso commerciale"
    Le librerie Zama usate dai [token confidenziali](../token-standards/confidential.md) sono sotto licenza
    BSD-3-Clause-Clear, che dichiara che **non viene concesso alcun diritto di brevetto**. Zama
    [descrive](https://www.zama.ai/post/open-source) una licenza di brevetto separata per l'uso commerciale. La
    licenza MIT di Registerwerk non la concede e non può concederla. Verifica le condizioni attuali di Zama prima
    di un uso commerciale.

## Dipendenze { #dependencies }

Le dipendenze vengono scaricate durante la compilazione e mantengono le proprie licenze. Se distribuisci
artefatti compilati, distribuisci anche loro. Le note riportano l'ultima verifica: nessuna dipendenza di
esecuzione è disponibile solo sotto GPL, LGPL o AGPL, e i componenti con copyleft debole (EPL, CDDL) sono
elencati. I comandi per ripetere la verifica sono nelle note e nella
[checklist di rilascio](releasing.md).

## Contributi { #contributions }

I contributi sono accettati con la licenza del file che modificano. Vedi
[CONTRIBUTING.md](https://github.com/makibytes/registerwerk/blob/main/CONTRIBUTING.md).

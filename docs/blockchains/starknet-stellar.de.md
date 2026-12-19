---
title: StarkNet & Stellar
description: Stand der Unterstützung und Konfiguration für die Blockchains StarkNet (Cairo) und Stellar (Soroban).
---

# StarkNet & Stellar { #starknet-stellar }

Registerwerk enthält Integrationen für Starknet und Stellar mit ausdrücklich benannten betrieblichen
Grenzen. Keine der beiden sollte ohne netzspezifische Tests als produktiv validiert gelten.

---

## StarkNet { #starknet }

StarkNet ist ein ZK-Rollup auf Ethereum, das die Smart-Contract-Sprache **Cairo** verwendet. Es bietet
Ethereum-gleichwertige Sicherheit bei deutlich niedrigeren Transaktionskosten.

### Unterstützte Token-Typen { #supported-token-types }

| Token-Enum | Beschreibung |
|---|---|
| `STARKNET_ERC20` | Cairo-Entsprechung von ERC-20 |
| `STARKNET_ERC3525` | Semi-fungibler Cairo-ERC-3525 – Tranchenanleihen |

### Status { #status }

`StarknetTokenService` sendet Transaktionen der Version 3: Er schätzt jede Gebühr mit
`starknet_estimateFee`, setzt die Ressourcengrenzen 50 % über der Schätzung und sendet nicht, wenn das
mögliche Maximum `registerwerk.chains.starknet.max-fee-fri` (Standard 50 STRK) übersteigt. Token-Verträge
werden über OpenZeppelins [Universal Deployer Contract](https://docs.openzeppelin.com/contracts-cairo/4.x/udc)
bereitgestellt, sodass ihre Adresse schon vor der Bestätigung der Bereitstellung bekannt ist. Eine
Bereitstellung gilt erst als bestätigt, wenn ihre Transaktion `SUCCEEDED` und `ACCEPTED_ON_L1` ist; eine
zurückgerollte oder abgelehnte Transaktion markiert sie als fehlgeschlagen. Für andere
Registertransaktionen gilt dieselbe Regel: Auf L2 akzeptiert bleiben sie ausstehend, was Stunden dauern
kann. `StarknetTransferSyncService` indexiert Übertragungsereignisse von ERC-20/ERC-3525.

`StarknetDevnetIT` führt den Pfad gegen starknet-devnet aus: Konto-Bereitstellung, beide
Token-Bereitstellungen, Ausgabe, eine Übertragung, Finalität und Indexierung. Der Test läuft in der CI
(lokal mit `STARKNET_DEVNET_IT=true`) in Wegwerf-Containern; er wurde nicht gegen Sepolia oder Mainnet
ausgeführt.

!!! note "Starknet-Operationen aus dem Backend"
    Für den Cairo-ERC-20 setzt das Backend Inhaber auf die Whitelist und entfernt sie, gibt aus (eine Zeichnung
    wird mit Whitelist und anschließendem Mint abgewickelt), friert eine Adresse ein und gibt sie frei und erzwingt
    eine Übertragung, signiert mit dem Registerkonto. Ein Sperrvermerk nach §16 erreicht den Cairo-ERC-20 und den
    ERC-3525 als Freeze; er gilt als bestätigt, sobald sein Block auf L1 final ist, was Stunden dauern kann.
    Burn, Pause und Supply-Cap sind nicht angebunden: Setzen Sie sie mit externen Werkzeugen on-chain durch und
    prüfen Sie das Ergebnis.

### Verträge { #contracts }

Die Cairo-Quellen liegen in `contracts/cairo/` (Scarb 2.22.0, Starknet Foundry 0.65.0, festgelegt in
`.tool-versions`). `EwpgERC20` baut auf der ERC-20-Komponente von OpenZeppelin Cairo Contracts 4.0.1 auf;
die Registerkontrollen (Whitelist, Freeze, Pause, Angebotsobergrenze, erzwungene Operationen,
zweistufige Übergabe) werden in ihrem Transfer-Hook durchgesetzt. `EwpgERC3525` implementiert ERC-3525
selbst (es gibt keine geprüfte Cairo-Basis). Beide zählen ganze Einheiten (0 Dezimalstellen) und verwenden
`ByteArray` für Namen und Symbole. Die Einstiegspunkte folgen der Starknet-Benennung (`balance_of`, nicht
`balanceOf`).

### Einrichtung je Netzwerk { #setup-per-network }

1. **Token-Klassen einmalig deklarieren**, mit einem eigenen kapitalisierten Konto:

    ```bash
    cd contracts/cairo && scarb build
    sncast --account <declarer> declare --contract-name EwpgERC20 --url <rpc-url>
    sncast --account <declarer> declare --contract-name EwpgERC3525 --url <rpc-url>
    ```

    Setzen Sie `STARKNET_ERC20_CLASS_HASH` und `STARKNET_ERC3525_CLASS_HASH` auf die ausgegebenen
    Klassen-Hashes (`registerwerk.chains.starknet.erc20-class-hash`, `.erc3525-class-hash`). Ohne sie wird
    die Bereitstellung des jeweiligen Vertrags abgelehnt.

2. **Kontoklasse wählen.** Setzen Sie `STARKNET_ACCOUNT_CLASS_HASH` auf den Klassen-Hash einer
    OpenZeppelin-Kontoklasse (Konstruktorargument: der öffentliche Schlüssel), die im Netz deklariert ist.
    Die Adressen der Betreiber-Wallets werden daraus abgeleitet; wählen Sie sie also, bevor Sie Wallets
    anlegen: Eine spätere Änderung verschiebt bestehende Konten nicht.

3. **Signierer anlegen.** Erzeugen (oder importieren) Sie im Betreiberportal eine `STARKNET`-Wallet und
    legen Sie sie als Standard der Starknet-Chain fest. Auf einer Starknet-Chain kann nur eine
    Starknet-Wallet signieren.

4. **Konto kapitalisieren und bereitstellen.** Senden Sie STRK an die Wallet-Adresse und verwenden Sie
    dann **Deploy account** auf der Wallet-Seite
    (`POST /api/v1/admin/starknet/chains/{chainConfigId}/account/deploy`; Step-up und ein zweiter
    Genehmiger). Das Konto bezahlt seine eigene Bereitstellung.

Die Klassen-Hashes sind Einzeleinstellungen, sodass eine Bereitstellung des Backends die Klassen eines
Starknet-Netzes bedient. Da Klassen-Hashes nur vom Inhalt der Klasse abhängen, ergeben dieselben Quellen
und derselbe Compiler auf Sepolia und Mainnet denselben Hash.

### Netzwerke { #networks }

| Netzwerk | Netzwerk-Enum | Hinweise |
|---|---|---|
| StarkNet Mainnet | `MAINNET` | Produktion — Klassen-Hash erforderlich |
| StarkNet Sepolia | `TESTNET` | Entwicklung/Test |

---

## Stellar { #stellar }

Die Smart Contracts von Stellar laufen auf **Soroban**. Registerwerk stellt dort einen eigenen regulierten
Token bereit.

### Unterstützter Token-Typ { #supported-token-type }

| Token-Enum | Beschreibung |
|---|---|
| `SOROBAN_RWA` | RWA-Token aus OpenZeppelin Stellar Contracts, der ganze Einheiten zählt (0 Dezimalstellen) |

### Verträge { #stellar-contracts }

`contracts/soroban/` (Rust; soroban-sdk 28,
[OpenZeppelin Stellar Contracts](https://github.com/OpenZeppelin/stellar-contracts) 0.8.0, die Version,
die die soroban-sdk-Version vorgibt) enthält drei Verträge. Das Registerkonto ist Admin und Manager aller
drei.

| Vertrag | Rolle |
|---|---|
| `registerwerk-rwa-token` | Mint, Burn, Zwangsübertragung, Wiederherstellung, Freeze ganzer Adressen und von Teilbeträgen, Pause. Gemultiplexte Zieladressen werden abgelehnt, sodass der Inhaber immer sichtbar ist |
| `registerwerk-identity-allowlist` | Der Identitätsprüfer des Tokens: die Allowlist verifizierter Inhaber des Registers mit benannten Wiederherstellungszielen. Identität und KYC bleiben off-chain |
| `registerwerk-compliance` | OpenZeppelins Compliance-Hooks, ohne Module |

Zum Bauen der Verträge wird `stellar contract build` (stellar CLI) benötigt.

### Einrichtung je Netzwerk { #stellar-setup-per-network }

1. **Vertragscode einmalig hochladen**, mit einem eigenen kapitalisierten Konto:

    ```bash
    cd contracts/soroban && stellar contract build
    for c in registerwerk_rwa_token registerwerk_identity_allowlist registerwerk_compliance; do
      stellar contract upload --wasm target/wasm32v1-none/release/$c.wasm --source-account <uploader> --network testnet
    done
    ```

    Setzen Sie `STELLAR_TOKEN_WASM_HASH`, `STELLAR_ALLOWLIST_WASM_HASH` und
    `STELLAR_COMPLIANCE_WASM_HASH` (`registerwerk.chains.stellar.*-wasm-hash`) auf die ausgegebenen
    Hashes.

2. **Stellar RPC für die Chain konfigurieren** (Betreiberportal → Netzwerkknoten). Die vorbelegte
    Testnet-Zeile verwendet `https://soroban-testnet.stellar.org`. Die SDF betreibt keinen öffentlichen
    Mainnet-RPC: Die vorbelegte Mainnet-Zeile ist mit einer Platzhalter-URL deaktiviert, bis Sie die eines
    Anbieters eintragen. Das Backend lehnt einen Knoten ab, dessen Netzwerk-Passphrase nicht zum
    Netzwerktyp der Chain passt.

3. **Signierer anlegen:** eine `STELLAR`-Wallet (Ed25519-Seed), als Standard der Chain festgelegt und mit
    XLM kapitalisiert (auf dem Testnet über Friendbot).

### Status { #stellar-status }

`SorobanTokenService` stellt einen Token in vier Transaktionen bereit (Compliance, Allowlist, Token,
Verknüpfung), jede wird abgewartet; ein geschlossener Ledger ist final, sodass eine Bereitstellung
bestätigt ist, sobald der Bereitstellungsaufruf abgeschlossen ist. Jede Gebühr ist durch
`registerwerk.chains.stellar.max-fee-stroops` (Standard 50 XLM) gedeckelt. Der Transaktions-Poller liest
Ergebnisse mit `getTransaction`.

`StellarTransferSyncService` bucht je Bereitstellung die Ereignisse `transfer` (einschließlich
Zwangsübertragungen und Wiederherstellungen), `mint` und `burn` aus Stellar RPC `getEvents`. Stellar RPC
bewahrt Ereignisse nur für ein Aufbewahrungsfenster von Tagen auf: Fällt ein Cursor heraus, stoppt der
Indexer mit einem Fehler, statt die Lücke zu überspringen, und bei einer erst nach diesem Fenster erstmals
indexierten Bereitstellung muss die Historie aus einem Archiv abgeglichen werden.

`StellarQuickstartIT` baut die Verträge, lädt sie in ein lokales Netz hoch, stellt über das Backend
bereit, setzt Inhaber auf die Allowlist, gibt aus, überträgt zwangsweise, vernichtet und indexiert. Der
Test läuft in der CI (lokal mit `STELLAR_QUICKSTART_IT=true`) in Wegwerf-Containern; er wurde nicht gegen
das öffentliche Testnet oder Mainnet ausgeführt.

!!! note "Stellar-Operationen aus dem Backend"
    Für den Soroban-RWA-Token setzt das Backend Inhaber auf die Allowlist und entfernt sie, gibt aus, friert eine
    Adresse ein und gibt sie frei und erzwingt eine Übertragung, signiert mit dem Registerkonto, das Manager des
    Tokens sein muss. Ein Sperrvermerk nach §16 erreicht den Token als `set_address_frozen`. Burn, Pause und
    Compliance-Änderungen sind nicht angebunden: Setzen Sie sie mit externen Werkzeugen on-chain durch und prüfen
    Sie das Ergebnis.

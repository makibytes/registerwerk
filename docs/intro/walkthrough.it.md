---
title: Un'emissione dall'inizio alla fine
description: Un'obbligazione, dalla bozza dell'emittente alle posizioni degli investitori, nei portali cliente e operatore, con video e schermate.
---

# Un'emissione dall'inizio alla fine { #an-issuance-from-start-to-finish }

Un'obbligazione va dalla bozza dell'emittente alle posizioni di due investitori. Emittente e investitori usano il portale clienti, il personale del registro il portale operatore. Immagini e video provengono da un'esecuzione con script sullo stack dimostrativo. Tutte le società e le persone sono inventate.

!!! note "Cosa c'è di reale"
    Il token è un vero contratto ERC-20 sulla chain di sviluppo locale della demo (Anvil, con il chain id di Sepolia). Nessuna rete pubblica viene toccata. **Non si muove denaro:** il passaggio del pagamento registra la conferma del registrar che il denaro è arrivato. La visita mostra come si comporta il software, non che un'emissione sia lecita.

<video controls preload="metadata" width="100%" poster="../../../assets/walkthrough/01-issuer-draft.png">
  <source src="../../../assets/walkthrough/issuance.mp4" type="video/mp4">
  Il tuo browser non può riprodurre il video; le schermate qui sotto mostrano gli stessi passaggi.
</video>

## 1. L'emittente prepara un'obbligazione { #draft }

L'emittente descrive lo strumento, sceglie la giurisdizione, allega un term sheet, seleziona Ethereum, testnet ed ERC-20 e invia la bozza in approvazione.

![Il modulo di nuova emissione nel portale clienti](../assets/walkthrough/01-issuer-draft.png)

## 2. Il registrar esamina e approva { #review-and-approve }

L'emissione compare nel portale operatore. La checklist KYC in questa schermata informa chi esamina; l'approvazione è possibile anche se segnala ancora documenti mancanti, come per questa società dimostrativa.

![L’emissione in esame nel portale operatore](../assets/walkthrough/02-registrar-review.png)

## 3. L'emittente fa il deployment, il registrar emette { #deploy-and-issue }

L'emittente distribuisce il token dal portale clienti. Quando il deployment è finale, il registrar segna l'asset come emesso, aprendo il mercato primario.

![Il deployment confermato](../assets/walkthrough/03-registrar-deployment.png)

## 4. Due investitori sottoscrivono { #subscribe }

Ogni investitore inserisce l'id dell'asset, comunicato dall'emittente, un wallet già associato alla sua società e l'importo. Insieme chiedono 12.000 unità di un'emissione da 10.000.

![L’ordine di sottoscrizione di un investitore](../assets/walkthrough/04-investor-order.png)

## 5. Il registrar assegna { #allocate }

Il secondo ordine viene ridotto a 4.000 unità. Il portale clienti non ha una schermata in cui l'emittente assegna, anche se l'API lo consente.

![L'assegnazione di un'emissione sovrasottoscritta](../assets/walkthrough/05-registrar-allocation.png)

## 6. Gli investitori accettano { #accept }

Ogni investitore accetta l'assegnazione e riceve un riferimento e una scadenza di pagamento.

![Le istruzioni di pagamento dopo l’accettazione](../assets/walkthrough/06-investor-payment.png)

## 7. Confermare il pagamento e presentare il regolamento { #file-the-settlement }

Con un codice monouso il registrar conferma che il pagamento è arrivato. Il regolamento ammette anche il wallet dell'investitore al token, quindi richiede un **secondo approvatore**: la finestra presenta la richiesta esatta e attende. In questa obbligazione un'unità vale un euro e non ci sono ancora le condizioni del prestito: il software non può quindi calcolare l'importo dovuto e registra quello inserito dal registrar ([limiti noti](../platform/known-limitations.md)).

![La finestra di regolamento in attesa di un secondo approvatore](../assets/walkthrough/07-registrar-four-eyes.png)

## 8. Una seconda persona approva { #second-approval }

Un responsabile della conformità vede la richiesta esatta nella sua casella delle approvazioni e la approva con il proprio codice. L'approvazione è monouso e legata a quella richiesta.

![La richiesta nella casella del secondo approvatore](../assets/walkthrough/08-approver-inbox.png)

## 9. L'investitore detiene la posizione { #position }

Il registrar conferma quindi con il proprio codice. Un'unica transazione `mintAndWhitelist` inserisce il wallet nella whitelist e conia. L'ordine resta in sospeso finché il conio non è finale e indicizzato, qui dall'[indicizzatore di riserva via RPC](../operator/indexers/evm-rpc.md); poi la sincronizzazione dei titolari accredita il registro.

![La nuova posizione nel portafoglio dell’investitore](../assets/walkthrough/09-investor-position.png)

## 10. L'emittente vede il registro { #register }

La vista dell'emittente elenca i due investitori con le loro unità.

![I titolari iscritti nella vista dell’emittente](../assets/walkthrough/10-issuer-register.png)

## Registrarlo da te { #record-it-yourself }

Lo script fallisce in caso di errori di pagina, errori di console e richieste non riuscite. Serve uno stack appena popolato, perché crea proprio questa obbligazione.

```bash
docker compose down -v && docker compose up -d --build --wait   # with a copy of .env.example.test
cd docs && npm ci && npm run record:walkthrough && ./scripts/render-walkthrough.sh
```

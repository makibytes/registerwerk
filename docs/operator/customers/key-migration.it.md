---
title: Spostare un titolare su un nuovo wallet
description: La migrazione di chiave dei titolari — come un titolare la cui chiave del wallet è persa, rubata o non più sicura porta le proprie posizioni su un nuovo wallet, e che cosa accade ai movimenti on-chain non eseguiti dal registro.
---

# Spostare un titolare su un nuovo wallet { #moving-a-holder-to-a-new-wallet }

!!! note "Traduzione eseguita da IA"
    Questa pagina è stata tradotta dall’inglese da un’IA e non è stata controllata da una persona. Fa fede la
    [versione inglese](key-migration.md).

La chiave del wallet di un titolare può andare persa, essere rubata o usare uno schema di firma di cui non ci si fida più.
Una **migrazione di chiave** sposta le posizioni di quel titolare su un nuovo wallet senza bisogno della vecchia chiave.
L’iscrizione nel registro resta la stessa, con il suo riferimento, i diritti di terzi e le restrizioni; cambia solo
l’indirizzo del wallet, dopo che la chain si è mossa.

!!! note "Comportamento tecnico, non un’affermazione giuridica"
    Che una modifica fatta così abbia effetto giuridico sui diritti del titolare dipende dal gestore, dallo strumento e
    dall’ordinamento. Registerwerk annota chi l’ha chiesta, come è stato identificato il titolare, chi l’ha approvata e che
    cosa si è mosso. Vedi le [note sull’eWpG](../../legal/ewpg.md).

## I passi { #the-steps }

| Passo | Chi | Protezione |
|---|---|---|
| Richiesta: vecchio wallet, nuovo wallet, motivo | Il titolare nel portale clienti (**My positions → Move to a new wallet**), oppure un `REGISTRY_ADMIN` per suo conto | Il titolare deve firmare un testo con il nuovo wallet se è un indirizzo EVM |
| Verifica dell’identità: metodo e dove è archiviata la prova | `REGISTRY_ADMIN` o `COMPLIANCE_OFFICER`, **non la persona che ha presentato la richiesta** | Step-up |
| Congelare il vecchio wallet (facoltativo) | `REGISTRY_ADMIN` | Nessuna, come ogni congelamento: non sposta nulla |
| Spostare le posizioni | `REGISTRY_ADMIN` | Step-up e un secondo approvatore (`HOLDER_KEY_MIGRATION`) |
| Conferma | Il registro, dalla chain indicizzata | — |

Dal lato del gestore è **Key Migration** nel portale del gestore (`/api/v1/holder-key-migrations`).

Una firma della **vecchia** chiave non viene mai accettata come prova di alcunché: quella chiave può essere proprio quella
rotta o rubata. Identificare il titolare in altro modo (di persona, con identificazione video, con una dichiarazione
autenticata da un notaio, richiamando un contatto già noto) e controllare che il nuovo indirizzo sia davvero il suo,
soprattutto dove non è stato possibile verificare alcuna firma (wallet non EVM e richieste presentate dal gestore).

Una richiesta viene rifiutata quando il titolare o uno dei due wallet è sottoposto a
[Sperrvermerk](../../compliance/sperrvermerk.md), il nuovo wallet è registrato a un altro titolare o detiene già uno degli
asset, uno dei wallet ha un’altra migrazione aperta o un ordine di sottoscrizione aperto, oppure il nuovo indirizzo non è
dello stesso tipo di chain del vecchio.

Può essere respinta (gestore) o ritirata (titolare, prima della verifica dell’identità) solo finché non è stato inviato
nulla.

## Che cosa si sposta e come { #what-moves-how }

| Posizione | Come si sposta |
|---|---|
| ERC-20 ed ERC-3643 su una chain EVM, ERC-20 su Starknet | Il registro forza il trasferimento. È confermato quando il saldo indicizzato e finalizzato del vecchio wallet è zero e le unità sono sul nuovo |
| Ogni altro standard di token, compresi Soroban (Stellar), Solana e Canton | Spostare le unità con gli strumenti dello standard, poi **Record transfer**. Occorre un trasferimento indicizzato e finalizzato dal vecchio al nuovo wallet; su Solana e Stellar, dove i trasferimenti tra titolari non si possono osservare, si accetta invece una dichiarazione scritta su come si è controllato |
| Un asset senza deployment | Si ripunta la sola iscrizione nel registro |

- **ERC-3643** richiede prima il nuovo wallet nel registro delle identità. La prima esecuzione lo registra; una volta
  confermato, usare **Send what is due** (di nuovo con un secondo approvatore).
- **Send what is due** si può ripetere senza rischi. Salta ciò che è in viaggio e ripete ciò che è fallito. Una posizione
  non inviata dice perché (per esempio, l’indicizzatore del deployment è in ritardo).
- Mentre la migrazione è in corso, il nuovo wallet ha un’iscrizione provvisoria di zero unità, così che il trasferimento
  possa raggiungerlo e la sincronizzazione dei titolari lo riconosca. Si chiude quando le unità sono arrivate.
- Dove la chain non mostrava nulla sul vecchio wallet (ancora nulla coniato) o non si può osservare, si conserva il numero
  di unità del registro.
- La chain riceve solo il riferimento `Registerwerk holder key migration <id>`, nessun dato personale.
- Le posizioni alla record date precedenti lo spostamento sono attribuite al nuovo wallet.

## Che cosa non si sposta { #what-does-not-move }

La pagina elenca ciò che il vecchio wallet conserva, perché lo si possa rimuovere: un collegamento del wallet a
un’organizzazione ([vincolare un wallet](../../customer/workspaces/company-admin.md#binding-a-wallet)), un’autorizzazione
da amministratore di un token o una posizione di prestito aperta (che solo la sua chiave può chiudere). La vecchia chiave
del titolare conserva questi diritti finché qualcuno non li rimuove.

Un vecchio wallet congelato **resta congelato**. Lo scongelamento è un’azione separata con un secondo approvatore, e dopo
un furto di solito non c’è motivo di farlo. Il vecchio wallet viene tolto dalla whitelist o dal registro delle identità del
token, così non gli si può più inviare nulla.

## Con una rottura di algoritmo dichiarata { #under-a-declared-algorithm-break }

Con un algoritmo dichiarato BROKEN, il registro rifiuta di firmare con esso, quindi il congelamento e il trasferimento
coattivo richiedono una [finestra di emergenza](../security/algorithm-break-playbook.md#first-hour-contain). Aprirla per il
tempo del lavoro e chiuderla dopo. Un nuovo wallet dello stesso schema rotto è un miglioramento solo finché la vecchia
chiave è esposta e la nuova no.

## Casi di divergenza { #divergence-cases }

Il registro sorveglia le unità mosse **senza di lui**: ogni trasferimento finalizzato (non un’emissione) che non ha inviato
esso stesso,

- in uscita da un wallet con una migrazione aperta, da quando è stata presentata la richiesta, e
- ovunque su una chain il cui schema di firma dei titolari è dichiarato BROKEN, da quando il registro l’ha visto così per
  la prima volta.

Un movimento da un wallet sostituito al suo nuovo wallet è atteso una volta registrata la verifica dell’identità, comunque
sia stato fatto. Ogni altro apre un caso in **Key Migration** (`/api/v1/register-divergences`), fa scattare l’alert
`RegisterDivergenceOpen` (`registerwerk_register_divergence_open_cases`) e, per i token ERC-20, ERC-721, ERC-1155 ed
ERC-3643, invia una **pausa** del token. Il caso dice che cosa è successo alla pausa; dove il registro non può mettere in
pausa (altri standard, o un algoritmo rotto senza finestra di emergenza), farlo a mano.

!!! warning "Conta anche il trasferimento del titolare stesso"
    Il registro non può distinguere un ladro dal titolare: un titolare che usa ancora un wallet in corso di migrazione
    mette in pausa il token per tutti. Chiedere ai titolari di non usare più il vecchio wallet, oppure impostare
    `REGISTER_DIVERGENCE_AUTO_PAUSE=false` e mettere in pausa a mano.

Confrontare il movimento con il registro, correggere ciò che va corretto e chiudere il caso con **Resolve** indicando che
cosa si è riscontrato (step-up). Un token in pausa resta tale finché non lo si riattiva, il che richiede un secondo
approvatore.

Si vede solo ciò che l’indicizzatore registra: una chain senza un indicizzatore funzionante non è sorvegliata, e i
trasferimenti tra titolari su Solana e Stellar non sono affatto osservabili.

Impostazioni:
[`REGISTER_DIVERGENCE_INTERVAL`, `_AUTO_PAUSE`, `_LOOKBACK`](../configuration/environment-settings.md#register-calendar-and-holder-sync).

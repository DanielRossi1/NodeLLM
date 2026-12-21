# Azioni messaggio e versioni — F2

Richiesta del 14 ottobre: modifica e
reinvia, rigenera, copia, orario piccolo per messaggio. Implementate e verificate il 14 ottobre; evidenze nel registro di verifica non distribuito.

- Un menu contestuale per messaggio, apribile da touch e tastiera, contiene
  soltanto azioni valide. Copia risposta estrae la risposta finale; Copia codice
  rimane vicino al blocco specifico. Errori clipboard sono visibili.
- Orario locale piccolo in basso a destra con data completa accessibile al tocco.
  `createdAt` persistito sui messaggi nuovi; quelli vecchi senza timestamp non
  ricevono un orario inventato. Non modifica ordine/priorità del nodo.
- Modifica e reinvia e Rigenera creano un ramo con riferimento al parent e
  all'indice di fork, preservando la versione precedente. Nessuna troncatura
  distruttiva del manifest originale. UI raggruppa i rami nella stessa chat.
- Ogni ramo ha storage/quote/versione propri. La creazione legge il prefisso
  dal server con ownership e versione, senza inviare tutto lo storico dal client.
  Copia record immutabili prima di commettere il manifest; fallimento conserva
  l'originale. Allegati conservano riferimenti condivisi secondo `attachments.md`.
- Rimuovere `runId` eseguibili dal prefisso copiato: continuare un vecchio run
  potrebbe recuperare il transcript successivo al fork o ripetere effetti.
  I risultati degli strumenti sono cronologia passata, non nuove autorizzazioni.
- Il ramo di rigenerazione termina all'ultimo user precedente alla risposta;
  quello di modifica contiene il nuovo testo di quel user. Si avvia sempre un
  nuovo job/run, con strumenti selezionati e policy/approvazioni correnti.
- Cambio chat/ramo disabilitato durante ammissione/generazione o richiede stop
  esplicito; risposte tardive non possono entrare nel ramo successivo.

Verifiche: originali invariati, versioni concorrenti 409, isolamento user, quote,
legacy senza timestamp, clipboard fallita, focus/Escape, rami con tool storici
senza replay, selezione versione dopo restart, target WebView e Firefox LAN.
Virtualizzazione, sintesi e recovery completo restano criteri distinti.

## Contratto implementato

- `POST /api/chats/{id}/fork`: expectedVersion, index, mode=`edit` o
  `regenerate`; text richiesto solo per edit (1..32000 caratteri). Solo
  chat paginata del chiamante, migrazione legacy prima del fork. HTTP 409
  per versione cambiata; il prefisso viene letto sotto il monitor workspace.
- Ogni fork crea un manifest atomico e record indipendenti. familyId, parentId,
  forkIndex e branchMode sono metadati costruiti dal server; branchCreatedAt
  mantiene stabile l'ordine delle versioni dopo nuovi messaggi. Il limite
  di 2000 chat/utente (le versioni contano una volta per chat, massimo 50 per chat, vedi chat-moderna.md), 2048 record/5 MiB ciascuna.
- `GET /api/chats/{id}/branches` elenca soltanto le versioni proprie.
  `PATCH /api/chats/{id}/family` archivia/ripristina la famiglia e DELETE
  elimina tutte le versioni. Le operazioni legacy sul singolo id restano
  compatibili; la cancellazione di una singola versione conserva gli allegati
  condivisi e la famiglia resta accessibile da un figlio se manca il parent.
- Menu su pressione lunga touch/pen, clic destro o Shift+F10/ContextMenu,
  senza ellissi visibili. Escape ripristina il focus; timestamp mantenuto.
  Elimina rimuove lo scambio con conferma: [contratto](message-hold.md).
  Clipboard fallita produce un messaggio.
- Selettore nascosto per una sola versione; drawer con un solo elemento per
  famiglia, in ordine di ultimo uso. Durante fork/generazione menu, selettore
  e cambio cronologia sono disabilitati; lo stop rimane nel composer.
- Il prefisso mantiene i record tool per lettura nello storico, rimuove tutti
  i runId e ricostruisce il trasporto user/assistant: nessun transcript futuro
  o effetto eseguito automaticamente. Nuova generazione usa policy correnti.

Suite host e target WebView/Firefox LAN: rigenera7/edit10, tre versioni,
originale intatto, ownership/versione/quota e file condivisi PASS. Primo
tentativo rilevava conflitto focus Escape con il handler globale del composer;
fix e regressione PASS. Evidenze in build/chat-actions/.

Harness Firefox usa il realm della pagina tramite [WebDriver BiDi](https://www.w3.org/TR/webdriver-bidi/#command-script-evaluate),
così condivide i moduli e la sessione effettiva; nessun bypass nel prodotto.

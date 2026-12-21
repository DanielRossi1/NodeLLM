# Chat moderna e rolling context

Richiesta dell'utente del 14 ottobre 2026: rolling chat come Unsloth e funzioni
dei client AI moderni, conservando un'app chiara senza comandi ridondanti.
Prima implementazione rolling/archivio verificata sul telefono:
[contratto e limiti](rolling-chat.md). I criteri seguenti includono lavoro restante.

## Comportamento richiesto

Per rolling chat si assume il comportamento del riferimento Unsloth consultato:
la conversazione continua anche quando lo storico supera la finestra del modello.
La cronologia e il contesto attivo sono separati. I vecchi turni restano leggibili,
mentre il backend seleziona ciò che entra nel prompt corrente. La finestra finita
del modello non viene presentata come memoria infinita. L'eventuale sintesi
persistente è una funzione distinta da implementare e verificare.

Riferimenti in sola lettura nel checkout fissato `d8696f7573d5231e6af07ca0b666e2292ffed940`:
`studio/backend/core/inference/context_window.py` (`fit_rolling_context`),
`studio/frontend/src/features/chat/utils/auto-compaction.ts` e
`studio/frontend/src/components/assistant-ui/compaction-notice.tsx`.
Il riferimento governa overflow e avvisi nel backend; non equivale a espandere
il contesto hardware. Studio è AGPL: nessuna copia di codice nell'app.

## Priorità e criteri di completamento

1. **Conversazioni lunghe.** Conteggio tramite tokenizer e template effettivi,
   includendo system prompt, preferenze, skills e schemi strumenti; riserva per
   output. Rimuovere dalla sola finestra attiva turni completi più vecchi,
   preservando istruzioni, ultimo turno e coppie tool call/result. Avviso sobrio
   quando la finestra cambia; errore utile se il solo ultimo turno non entra.
   Confine del contesto isolato per utente/chat/ramo e coerente al riavvio.
2. **Storico sostenibile.** Archivio e caricamento paginati, quote esplicite,
   migrazione delle chat esistenti. `/api/jobs` conserva il cap di 64 messaggi e
   64 KiB; il nuovo archivio supera il limite legacy di 128 messaggi con pagine,
   2048 record e 5 MiB/chat. La UI virtualizzata è verificata su WebView/LAN:
   [finestra 64+1, focus e streaming](chat-timeline.md);
   non invia tutto lo storico a ogni turno e non lo cancella quando scorre il contesto.
3. **Azioni messaggio.** Copia risposta, modifica e reinvia, rigenera, stop.
   Revisione richiesta: menu su pressione lunga senza ⋯, Elimina include
   la risposta e i tool dello scambio: [contratto](message-hold.md).
   Menu contestuale accessibile anche da tastiera; azioni soltanto quando valide.
   Modifica/rigenerazione conservano le versioni come rami selezionabili.
   Nessun replay automatico di effetti degli strumenti durante una rigenerazione.
   Implementate e verificate su host/WebView/Firefox LAN il 14 ottobre:
   [contratto delle versioni](chat-actions.md), evidenze nel registro di verifica non distribuito.
4. **Stato del lavoro.** Streaming progressivo, riconnessione/ripresa della vista,
   distinzione coda/generazione/tool/approvazione. Chiusura della pagina non perde
   il run; arresto/crash non ripete esecuzioni esterne. Indicazione del contesto
   disponibile solo nei dettagli, con token reali quando il runtime li espone.
   P13/P14 visualizzazione e scroll verificati: [contratto](chat-reasoning-scroll.md).
   Recovery tool ASK dopo force-stop verificato; recovery job/download completo ancora aperto.
5. **Strumenti leggibili.** Schede ripiegabili per chiamata, argomenti, approvazione,
   output e fonti cliccabili. Stessi permessi master/client, nessuna autorizzazione
   da prompt, skill o risposta modello. Prova reale modello→sandbox→risposta.
   Verificato in `build/tool-cards/anchor-*`; [contratto](tool-cards.md).
6. **Usabilità.** Ricerca per titolo verificata in build/history-search; rinomina verificata
   su host/Android/Firefox in [history-title.md](history-title.md). Ricerca nel
   corpo verificata su host/WebView/LAN in [history-body.md](history-body.md),
   con batch limitati e isolamento owner. Export/import JSON verificato il16ottobre,
   [quote, versioni/Work, note allegati e recovery](history-transfer.md); originali
   degli allegati esclusi, nessun replay o permesso importato. Formule approvate e verificate:
   [contratto e limiti](math.md). Ricerca nella cronologia, rinomina, archivio, export/import con
   isolamento e controlli di formato. Accesso ricordato esplicito e logout
   verificati, incluso riavvio Firefox: [contratto](browser-access.md).
   QR e guida TLS restano aperti. Allegati/documenti/citazioni collegati a storage per utente e RAG;
   niente pulsanti abilitati prima che il backend sia effettivamente disponibile.

## Architettura e verifica

- Gateway unico per chat nativa, browser e API; il client non decide quali
  istruzioni o strumenti diventano attendibili durante la compattazione.
- Adapter di conteggio nativo deve riutilizzare la stessa preparazione del prompt
  della generazione. Evitare una seconda implementazione dei prefissi di thinking.
- Il conteggio non deve attendere un lock di inferenza sul thread HTTP; il lavoro
  preparatorio rientra nel lifecycle del job, con cancellazione e priorità master.
- Prima finestra a turni interi; sintesi/checkpoint e recupero dei turni archiviati
  richiedono budget, provenienza e test propri. Un riassunto resta contenuto
  della conversazione e non riceve privilegi o ruolo system.
- Regressioni: sotto soglia prompt/output invariati; oltre soglia nessun overflow,
  turno recente conservato, tools correlati, Unicode/code lunghi, riavvio e rami,
  nessuna contaminazione fra utenti. Confronto numerico dove cambia il runtime.
- UI/WebView e Firefox LAN, modello reale e conversazione oltre contesto sul
  telefono. Le prove devono isolare le modifiche e conservare i dati personali.

## Work per progetti di codice (richiesta15 ottobre)

Selettore Chat/Work in alto, progetti nel drawer Work e workspace file/editor/
conversazioni separati dalla chat normale. Contratto, quote e prove in
[work-projects.md](work-projects.md). File owner-scoped e Save/Apply/Run espliciti;
QuickJS/MicroPython nelle sandbox esistenti, nessun terminale, pacchetto esterno
o tool permission implicito. La cronologia disattivata non viene riattivata.

## Risposta interrotta (18 dicembre 2026)

Stop, nuovo messaggio, scadenza o annullamento: il testo visibile già generato non
si scarta. Il nodo lo legge dal job attivo prima di fermarlo (`InterruptedTurn`) e lo
salva come risposta del run (`interrupted: true`, `state: CANCELLED`); il ragionamento
resta nel proprio campo e una chiamata strumento incompleta viene tagliata (resta la
prosa che la precede, nulla viene eseguito). Il client salva un normale messaggio
assistant completo con `finishReason: CANCELLED` e mostra sotto la bolla il marcatore
"Stopped"; Regenerate, Edit e Copy restano attivi e il messaggio entra nel contesto del
turno successivo (un run interrotto è continuabile con `previousRun`). Se non è stato
scritto nulla di visibile non si salva né si mostra nulla (nessuna bolla, nessuna nota);
resta solo l'errore del nodo quando c'è un motivo (limite di tempo, progetto rimosso).
Il messaggio "cancelled before any text was written" era scorretto: l'output del run
veniva compilato solo a completamento. Prove: `ConversationInterruptedChecks.kt`,
`tools/chat_run_terminal_checks.mjs`. Il client che chiude `/v1/chat/completions` in
streaming annulla il job come prima; non esiste una conversazione dell'app da salvare.

## Limite di chat per utente (19 dicembre 2026)

Prima ogni chat e ogni versione (modifica o rigenerazione) contavano contro un limite
di 100 per utente e, raggiunto, l'invio falliva con un generico "Could not save".
Ora si contano le chat (famiglie di conversazione), non le versioni: l'originale e
tutte le sue versioni valgono una chat. Limiti in `HistoryLimits`: 2000 chat per
utente e 6000 record in tutto (tetto fisico di spazio: i record
sono file JSON a pagine, la cronologia non supera quindi qualche decina di MiB per
utente nei casi normali). Le versioni di una chat non hanno tetto proprio e non
vengono mai eliminate automaticamente: solo la cancellazione esplicita dell'utente le
rimuove. A 2000 chat la risposta e' HTTP 413 `HISTORY_LIMIT` con il
messaggio "You have N chats, the limit is M. Delete or archive old chats to continue.";
a 6000 record (chat piu' versioni) una nuova chat o versione e' rifiutata con
"You have N saved chats and versions, the limit is M. Delete old chats or versions to
continue." senza cancellare nulla. Importazione: ogni chat del backup
conta come nuova chat. Il conteggio esatto per famiglia legge i metadati solo quando i
record raggiungono il limite delle chat. Il limite per singolo backup (100 chat,
4096 messaggi) e' separato. Prova: `HistoryLimitChecks.kt`.

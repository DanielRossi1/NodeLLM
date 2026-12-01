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

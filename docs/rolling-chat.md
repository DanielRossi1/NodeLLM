# Rolling chat e archivio incrementale

Implementazione originale NodeLLM; comportamento ispirato al riferimento descritto
in `chat-moderna.md`, senza copiare sorgente AGPL. Evidenze nel registro di verifica non distribuito.

## Contesto attivo

La chat abilita `parameters.rollingContext`; le API conservano il default `false`.
Il tokenizer e il template sono quelli del modello caricato, con gli stessi
flag BOS e le stesse istruzioni, preferenze, skills e schemi strumenti usati dalla
generazione. Il conteggio avviene nel worker di inferenza, con cancellazione.
Si riserva `maximumTokens` per l'output. Quando serve, si tolgono soltanto vecchi
turni user completi dalla finestra attiva, insieme alle loro risposte/tool result.
L'ultimo turno e le istruzioni restano protetti; se non entrano, nessun decode
parte e i token output prenotati vengono rimborsati.

Il trasporto resta limitato a 64 messaggi, 32000 caratteri UTF16 e richieste
inferiori a 64 KiB. Il client mantiene i turni recenti entro questi vincoli prima
del conteggio nativo: caratteri e byte non sono presentati come stime di token.
Il backend applica lo stesso confine ai transcript strumenti cresciuti internamente.
`contextWindow` distingue rimozioni per trasporto e per finestra token reale.
L'avviso «Contesto aggiornato» compare soltanto quando vengono esclusi turni.
Non c'è una sintesi automatica o una memoria infinita del modello.

Il client reinvia la risposta finale senza il blocco di reasoning; lo storico
conserva l'originale. `previousRun` viene usato soltanto se l'ultimo assistant
appartiene a quel run: scambi successivi senza strumenti non possono essere saltati.
Il percorso strumenti conserva nel server il transcript tipizzato e non ricava
permessi dal testo della cronologia.

## Archivio

Le chat legacy restano leggibili. Il client migra al protocollo incrementale oltre
96 messaggi o 48000 byte, mantenendo l'ID. Massimo 2000 chat per utente (versioni escluse, 50 per chat); ogni chat
paginata ammette 2048 messaggi e 5 MiB di JSON archiviato. Un messaggio testuale
ammette 128000 caratteri UTF16. I limiti restituiscono errori, senza troncare lo storico.

- `POST /api/chats/archive`: `{title}` crea una chat paginata.
- `POST /api/chats/{id}/migrate`: `{}` migra una chat legacy.
- `GET /api/chats/{id}`: metadati, `paged`, `version`, `totalMessages`.
- `GET /api/chats/{id}/rows/{start}`: massimo 16 record/pagina, `next` e versione.
- `POST /api/chats/{id}/messages`: `{expectedVersion,messages}` aggiunge fino a 16 record.
- `PATCH /api/chats/{id}/messages/{index}`: `{expectedVersion,offset,text,changes}`
  conserva il prefisso UTF16 indicato e sostituisce la coda. Il client evita di
  spezzare coppie surrogate negli offset e nei chunk da 8192 unità UTF16.
- Archivio/eliminazione usano gli endpoint già esistenti della chat.

Ogni modifica scrive record immutabili e poi commette un manifest atomico; una
scrittura fallita conserva i record precedenti. Conflitti di versione danno
`409 CHAT_CHANGED`. L'utente autenticato determina lo spazio, senza path dal client.
La migrazione commette il nuovo archivio prima di rimuovere il file legacy.

## Limiti e prove

Host: turni/coppie tool, cancellazione, refund prima del decode, 140 messaggi,
riapertura dopo restart, isolamento, migrazione, conflitti, errore di commit,
chunk emoji e input oversize. Target: `RollingSmoke` confronta conteggio reale
con promptTokens della generazione e verifica no-op, overflow e cancellazione;
il confronto numerico usa la baseline precedente, mai ricatturata col nuovo JNI.

La UI carica pagine dallo storage e conserva il testo dell’archivio finito,
montando soltanto la finestra visibile: [virtualizzazione](chat-timeline.md) e
[rami](chat-actions.md) sono verificati. Sintesi, recovery completo del job e
pulizia degli orfani dopo un crash durante il commit restano da implementare. Non si dichiara uno
speedup o un miglioramento qualitativo del modello sulla base di questi smoke.

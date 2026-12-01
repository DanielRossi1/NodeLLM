# Cache del prefisso di sistema

Stato: **compilato e verificato su host**. Nessuna misura sul telefono in questa fase: i guadagni attesi sono stime
(vedi sotto), non dati.

## Problema

Il primo messaggio di una chat nuova paga il prefill dell'intero prefisso stabile (messaggio di sistema, istruzioni,
indice delle skill, schema degli strumenti). Sul telefono con MiniCPM5 Q4_K_M il prefisso di circa 1331 token costa
circa 26 s (circa 51 token/s). La cache della KV era a slot unico: un'altra richiesta, una cancellazione o un errore la
svuotavano, e il prefisso veniva ricalcolato.

## Contratto

- **Chiave**: proprietario della richiesta (hash derivato dall'identità), formato KV, contesto e dimensioni di batch.
  Un'istantanea non esce mai dalla propria chiave; il proprietario è un hash, non testo del prompt.
- **Confine**: i token che il messaggio di sistema condivide con il prompt completo, calcolati renderizzando il solo
  messaggio di sistema con gli stessi strumenti (`native/prefix-snapshot-engine.cpp`, `system_prefix_tokens`). Nessuna
  assunzione sul formato del template; sotto 32 token non si salva nulla.
- **Ripristino**: si carica solo se il prefisso salvato coincide token per token con il prompt. Un fallimento svuota il
  contesto e il turno ricalcola (nessun stato parziale).
- **RAM**: budget di 96 MiB (`kPrefixMemoryBytes`), LRU; un'istantanea più grande del budget non viene tenuta in RAM.
- **Disco**: `files/prompt-cache/`, un file per istantanea, nome = tag del modello + hash di chiave e token. Scrittura
  atomica (file temporaneo, `fsync`, rename), validazione in lettura (magic, chiave, token esatti, dimensioni), file
  non valido eliminato. Budget 256 MiB, rimozione dei più vecchi per data di modifica.
- **Tag del modello**: FNV-1a 64 di nome, dimensione e data di modifica del file GGUF. Non è l'hash SHA-256 del file: un
  file sostituito con stessa dimensione e stessa data di modifica riuscirebbe a riusare la cache. Il rischio è accettato
  per evitare di leggere 1-2 GB a ogni caricamento; va rivisto se la libreria permette file con mtime invariato.
- **Limiti di modello**: nessuna istantanea per modelli ricorrenti o ibridi; con finestra scorrevole solo se il prefisso
  sta dentro la finestra (nulla viene scartato).

## Warm-up

- Dopo ogni caricamento parte subito un thread in background (nessuna attesa della coda vuota). Attende solo un cambio
  di modello in corso. Replica il prefisso con le stesse istruzioni, skill e strumenti della firma.
- **Firma**: l'ultimo prefill del master, salvato accanto ai file (`PrefixSignature.of`). Se non esiste ancora (prima
  installazione, nessun turno del master), la firma è **sintetizzata** dalle impostazioni correnti del master
  (`PersonalTurn.defaultMaster`): profilo (istruzioni, effort di ragionamento, approvazioni), indice delle skill, nessuno
  strumento selezionato nel composer, proprietario del master. È lo stesso percorso di un primo turno con valori
  predefiniti, verificato da `PersonalTurnChecks`. Il tempo di prefill non è noto: vale 0, quindi un modello in
  streaming salta il warm-up finché non esiste una firma misurata.
- **Richieste in coda**: non interrompono il warm-up. Una richiesta arrivata durante il warm-up attende il lock nativo e
  riusa l'istantanea che il warm-up sta costruendo, invece di rifare lo stesso prefisso.
- **Limite**: il warm-up occupa il lock per al massimo 60 s (`RUN_LIMIT_MILLIS`); oltre, si ferma al blocco successivo
  (64 token). Si ferma anche al cambio del modello o all'inizio di un altro cambio (`PrefixWarmupPolicy.stopReason`).
  Una richiesta con prefisso diverso attende al più il resto del warm-up prima del proprio prefill: è il costo
  accettato per non duplicare il prefill di una richiesta corrispondente.
- Modelli in streaming: saltato se il prefill misurato supera 60 s (`STREAMED_LIMIT_SECONDS`).
- Nessun gate termico o di batteria: non esiste un segnale verificato su questo dispositivo. Da aggiungere dopo misure.
- **Log** (tag `NodeLLM`): `Prefix warm-up done: N prefix tokens of M, source=ram|disk|built, ms=…`;
  `Prefix warm-up stopped (motivo)…` con `model-changed`, `model-switch` o `time-limit`; `Prefix warm-up skipped: …`
  (streaming oltre il limite, modello cambiato); `Prefix signature synthesized …` quando la firma è sintetizzata;
  `Prefix signature ignored: …` per una firma danneggiata.

## Telemetria

- Ogni turno riporta `prefixSource` in `timings`: 0 decodificato, 1 RAM, 2 disco.
- `memorySnapshot` del motore include `prefixBytes`, `prefixEntries`, `prefixMemoryHits`, `prefixDiskHits`,
  `prefixMisses`, `prefixDiskSaves`.

## Limiti espliciti

- La firma sintetizzata usa le impostazioni correnti: se il primo turno reale cambia strumenti o skill, il prefisso non coincide e si paga il prefill una volta.
- Il tempo di prefill della firma sintetizzata è sconosciuto (0): in streaming il warm-up non parte prima del primo turno del master.
- Il proprietario è separato per utente: utenti diversi non condividono il prefisso (scelta prudente; costa un prefill per
  utente).
- Il salvataggio su disco avviene nel thread della generazione dopo il prefisso: una scrittura lenta ritarda il primo
  token. Non misurato.
- Non c'è controllo della RAM disponibile prima di tenere 56 MB di istantanea. Il budget è fisso.
- Il ripristino avviene con `llama_state_seq_set_data_ext`; la correttezza numerica è verificata solo sul modello tiny.

## Verifiche

| Verifica | Esito | Dove |
| --- | --- | --- |
| Store RAM: cap, LRU, match esatto, sostituzione | PASS | `native/prefix-snapshot-tests.cpp` (check.sh) |
| File su disco: round trip, chiave/token/troncatura/magic errati eliminati, prune, rimozione per tag | PASS | stesso file |
| Logit: prefisso ripristinato da RAM e da disco == decodifica completa | PASS, differenza max 0 | `native/prefix-snapshot-llama-tests.cpp` (streaming-host-tests.sh) |
| Stato danneggiato rifiutato, contesto vuoto | PASS | stesso file |
| Politica core: coda, streaming, tag, codec, firma | PASS | `core/.../PrefixCacheChecks.kt` |
| Generazione completa con proprietario reale e JNI | **non verificato su host** (richiede JNIEnv e template reale) | telefono |
| Guadagno sul telefono | **non misurato** | telefono |

## Guadagno atteso (stima, da verificare)

Con il prefisso di 1331 token e il ripristino da RAM o disco, il primo messaggio dovrebbe scendere dai circa 26 s del
prefill a qualche centinaio di millisecondi più il tempo di lettura del file (circa 56 MB). La lettura è una stima a
0,8 GB/s, non una misura: va misurata sul telefono con `timings.prefixSource` e `prefillMs`.

## Aggiornamento (24 novembre, solo host)

- **Firme per tipo di strumenti**: una firma per modello e tipo (`<tag>.<tipo>.signature`). Il tipo `chat` è un turno senza
  strumenti di lavoro (`skills.read` e `user.ask` non contano); gli altri tipi hanno un digest dei nomi degli strumenti.
  Al massimo tre firme per modello, le più recenti; il vecchio file `<tag>.signature` viene rimosso.
- **Warm-up**: replica la firma `chat` se esiste, altrimenti la più recente. Gli altri tipi non vengono scaldati al
  caricamento: il loro prefisso viene ripreso dal disco (o costruito) al primo turno di quel tipo.
- **Native, miss**: un miss non svuota più il KV già riusato. Solo un ripristino fallito (che svuota il contesto)
  azzera il riuso. Logica in `native/prefix-restore.hpp`, test llama in `native/prefix-snapshot-llama-tests.cpp`.
- **Firma sintetizzata**: prima di ogni turno salvato usa gli strumenti di una chat predefinita (`DefaultChatTools`:
  `skills.read` e `user.ask`; `skills.create` solo se la policy è ALLOW o il turno chiede di salvare una skill, vedi `DefaultChatTools`), con lo stesso protocollo del modello.
  È verificata uguale alla firma del primo turno reale (`DefaultChatChecks`). Resta da fare: la lista del composer nel
  web (`web/tool-controls.js`, `mode()`) è ancora una copia lato client; il lato server è l'unica definizione usata.
- **Verifica**: `tools/prefix_invariance_checks.py` (template minicpm5 in `native/template-tests/fixtures`) e
  `PrefixKindChecksKt`. Nessuna misura sul telefono.

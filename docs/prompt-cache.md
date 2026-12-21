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
  non valido eliminato. Budget dinamico (`prefix_disk_budget`, calcolato a ogni salvataggio su disco): un ottavo dello
  spazio disponibile alla cache, cioè spazio libero del volume più i byte già occupati dai file della cache, limitato
  tra 256 MiB (`kPrefixDiskMinBytes`, il vecchio budget fisso) e 1 GiB (`kPrefixDiskMaxBytes`). Così la cache non si
  riduce solo perché ha riempito il disco. Con 256 MiB una istantanea da ~100 MB veniva eliminata dal salvataggio di
  un'altra (log del telefono 16/12: il file a 1300 token rimosso al salvataggio del file a 529 token, poi il turno
  successivo ricalcolava da zero). Rimozione dei più vecchi per data di modifica; l'istantanea appena scritta non viene
  mai rimossa. Ogni rimozione registra una riga `Prefix snapshot evicted: tokens=<nome file>, bytes=…, budget=…, used=…`
  (il nome file è un hash: i token non compaiono nel nome), così una futura miss è spiegabile dal log.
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
- **Limite**: il warm-up procede a blocchi di 1024 token (`PrefixWarmupSchedule`). Ogni blocco salva il prefisso al suo
  termine (`native/prefix-progress.hpp`); un warm-up interrotto riparte dall'ultimo blocco salvato, senza ricominciare. Il
  limite di un blocco deriva dal tasso di prefill misurato nella firma (`PrefixWarmupPolicy.chunkLimitMillis`, con margine
  1,25, tra 30 s e 600 s); senza tasso misurato vale 180 s. Un blocco oltre il limite si ferma al batch successivo, senza
  salvare il blocco. Se l'intero prefisso è già salvato, il warm-up lo ripristina e non decodifica nulla.
  Una richiesta in coda ferma il warm-up al batch successivo e riusa il blocco più lungo già salvato.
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
- Non c'è controllo della RAM disponibile prima di tenere 56 MB di istantanea. Il budget RAM è fisso; il budget disco è dinamico (vedi Disco).
- Il ripristino avviene con `llama_state_seq_set_data_ext`; la correttezza numerica è verificata solo sul modello tiny.

## Verifiche

| Verifica | Esito | Dove |
| --- | --- | --- |
| Store RAM: cap, LRU, match esatto, sostituzione | PASS | `native/prefix-snapshot-tests.cpp` (check.sh) |
| File su disco: round trip, chiave/token/troncatura/magic errati eliminati, prune, rimozione per tag | PASS | stesso file |
| Budget disco dinamico: tabella (minimo 256 MiB, massimo 1 GiB, cache contata come disponibile, valori estremi senza overflow), riga di log di rimozione | PASS | `native/prefix-snapshot-tests.cpp` (check-native.sh) |
| Logit: prefisso ripristinato da RAM e da disco == decodifica completa | PASS, differenza max 0 | `native/prefix-snapshot-llama-tests.cpp` (streaming-host-tests.sh) |
| Stato danneggiato rifiutato, contesto vuoto | PASS | stesso file |
| Politica core: coda, streaming, tag, codec, firma | PASS | `core/.../PrefixCacheChecks.kt` |
| Generazione completa con proprietario reale e JNI | non verificato su host (richiede JNIEnv e template reale); **verificato sul telefono** il 16/12 (n=1) | telefono |
| Guadagno sul telefono | **misurato in un solo caso** (turno «grazie» dopo un grafico, n=1, 16/12): vedi l'aggiornamento del 16 dicembre, seconda parte | telefono |
| Budget disco dinamico sul telefono | in uso senza errori (n=1); la riga di rimozione **non è stata osservata**, perché non ci sono state rimozioni | telefono |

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

## Aggiornamento (warm-up progressivo, solo host)

- Causa: con un prefisso di 2869 token e 8,8 token/s il prefisso richiede circa 322 s, ma il limite fisso di 180 s
  interrompeva il warm-up prima del salvataggio al confine: il lavoro era sempre scartato.
- Nativo: `plan_prefix` riceve `prefill_until`; il ripristino prova il prefisso intero, poi i blocchi salvati sotto il bersaglio;
  il salvataggio avviene al bersaglio. Il ripristino dei blocchi vale anche per i turni utente.
- Verifiche host: `PrefixWarmupScheduleChecks` (ripresa dal blocco salvato, limite proporzionale al tasso, riuso del
  prefisso intero senza decodifica, annullamento da turno utente, blocco oltre il limite non salvato) con motore finto che
  segue le regole native; `prefix-progress-tests` (candidati di ripristino); tutti i 410 check Kotlin host PASS.
- Non verificato: logit di un prefisso ripristinato da blocco rispetto alla decodifica completa, e tempi sul telefono.


## Aggiornamento (memoria libera al salvataggio, solo host)

- Causa: una misura sul telefono (5,4 GB, MemAvailable 2,4-2,7 GB a riposo con modello caricato) ha mostrato che il salvataggio
  non controllava la memoria: il file su disco viene mappato condiviso e riempito (pagine sporche fino a 120-147 MB), poi
  resta nella page cache. Un riavvio con «System is deadlocked on memory» è avvenuto durante un prefill freddo di 333 s con un
  salvataggio di 147 MB; la causa non è confermata.
- Salvataggio: `prefix-snapshot-save.hpp` controlla MemAvailable (lettore iniettabile, stessa regola e riserva di
  `kv_growth_allowed`) prima di scrivere su disco o in RAM. Sotto la soglia il salvataggio è saltato con una riga di log
  «Prefix snapshot save skipped: low memory ...» (non un errore); il warm-up si ferma con i blocchi già salvati.
- Pagine: dopo `fsync` il file scritto viene rilasciato dalla page cache con `posix_fadvise(DONTNEED)`, best-effort.
- Warm-up: il primo controllo di un blocco freddo verifica la RAM libera (512 MiB: riserva di 256 MiB più margine per il
  blocco, valore di policy non misurato). Il ripristino da disco non decodifica e non viene trattenuto. Motivo di stop
  `low-memory`, riportato come interruzione normale.
- Verifiche host: `prefix-snapshot-guard-tests` (soglia con lettore finto, riga di log, fadvise non supportato) e
  `prefix-snapshot-safety-tests` invariato; `PrefixWarmupScheduleChecks` (stop `low-memory` con blocchi conservati, nessun
  ciclo, regola di soglia); tutti i test host prefix/kv-growth PASS.
- Non verificato: sul telefono (nessun build APK né installazione in questa sessione), la causa del riavvio, la soglia
  da misurare su MemAvailable, e l'effetto di `fadvise` sulla page cache reale.

## Aggiornamento (14 dicembre 2026, misure sul telefono)

Fonte: `build/screens-20261214T073615Z` (logcat, `mem.tsv`, `notes-summary.txt`); APK `cf44bf7b…`, 479.649.069 byte.
Modello: Ternary-Bonsai-2-4B-Q2_0 (nome del file nei log), prefisso di 2946 token.

- **Warm-up a blocchi, cache fredda**: tre blocchi salvati.

  | Blocco | Confine | Token nuovi | Prefill | Tasso | Snapshot |
  | --- | ---: | ---: | ---: | ---: | ---: |
  | 1 | 1024 | 1024 | 116,5 s | 8,8 token/s | 86.270.772 byte |
  | 2 | 2048 | 1024 | 121,4 s | 8,4 token/s | 119.849.780 byte |
  | 3 | 2869 | 821 | 101,3 s | 8,1 token/s | 146.772.012 byte |

  Completamento in 339,8 s (`Prefix warm-up done … reused=2048`). Ogni blocco è salvato con `disk=mapped ram=page-cache`.
- **Primo turno del master**: `prefill tokens=118 reused=2869 ms=13564` (13,6 s). Prima, lo stesso prefisso costava circa
  333 s (run del 13/12, `build/screens-20261213T225510Z/logcat-warmup.txt`, 2948 token, reused 0).
- **Ricarica dal disco**: `Prefix warm-up done … source=disk, ms=228, reused=2869` (0,2 s).
- **Correzioni trovate sul telefono e fatte nel sorgente**:
  - il tasso di prefill era calcolato sul prompt intero: il limite di blocco scendeva a 30 s e il blocco era annullato senza
    salvataggio (`limit=30000ms … cancelled=true`). Ora `PrefixRate.measure` usa i soli token nuovi (`core/.../PrefixRate.kt`).
    Il limite resta a 180 s finché non c'è un tasso misurato: in tutti e tre i blocchi del run è `limit=180000ms`.
  - le chat con tipo derivato restavano congelate come «testo». Regola versione 2 (`gateway/.../ChatKind.kt`,
    `RULE_VERSION = 2`).
- **Memoria** (`mem.tsv`): MemAvailable minimo 2.383.832 kB, Dirty massimo 77.392 kB, Writeback massimo 61.716 kB. Swap usata
  circa 484 MB e 519 MB in due istantanee. PSI e `swappiness` non sono leggibili dalla shell (`Permission denied`).
- **Riavvio del 14/12**: `sys.boot.reason` = `kernel_panic` (`build/screens-20261214T065957Z-reboot-diag/boot.txt`). La
  frase «System is deadlocked on memory» è riportata dalla sessione, non trovata con grep nei file `dropbox-*`. Il
  coinvolgimento della cache non è confermato.
- **Aperto**: `Cached` resta alto (2,52-2,65 GB nei campioni 07:39-07:44). Il sorgente di `native/prefix-snapshot-write.hpp`
  (modificato alle 08:53, dopo l'APK delle 08:35) chiama `posix_fadvise` dopo `munmap`: la modifica non è nell'APK provato
  e non è misurata.
- **Non verificato**: la correttezza numerica del blocco ripristinato (logit contro decodifica completa) sul telefono; il
  comportamento di `fadvise` sulla page cache reale; la dimensione del modello (2B o 2-4B), perché il GGUF non è sull'host.

## Aggiornamento (16 dicembre 2026, seconda parte, telefono n=1)

Fonte: `build/screens-20261216-verify2/` e `build/screens-20261216-final2/`; APK `6dc04710…` (457.571.071 byte).
Nessun FATAL, nessun ANR, nessun riavvio, schermata di blocco mai mostrata.

- **Causa del turno «grazie» freddo dopo un grafico**, in due parti:
  - il puntatore visivo restava nel messaggio di sistema se un turno precedente citava un grafico. Il puntatore ora dipende
    solo dal turno utente più recente e dagli strumenti offerti (test `ShortTurnPrefixChecks`);
  - il budget del disco, fisso a 256 MiB, eliminava l'istantanea da 1300 token: le istantanee pesano 70–106 MB, tre confini
    superavano il budget, e l'eliminazione era silenziosa. Il budget è dinamico, `clamp((spazio libero + cache)/8, 256 MiB, 1 GiB)`,
    e ogni rimozione scrive `Prefix snapshot evicted: …`. Test nativi: `disk_budget_table_checks`, `disk_budget_checks`,
    `evict_line_check`.
- **Risultati sul telefono**:
  - «grazie» dopo il grafico: `source=disk boundary=1300 reused=1300`, prefill di 169 token in 18,95 s (prima: `reused=0`,
    1441 token, 169 s);
  - turno successivo: reused 1300 di 1616 (316 token, 35,8 s);
  - «ciao» poi «come stai?»: reused 1300 di 1448 (89,8%).
- **Turno del grafico**: resta freddo, 1891 token, 211 s, confine 1618. Il blocco strumento del grafico cambia il messaggio di sistema.
- **Non verificato**: il valore del budget non viene registrato al salvataggio (il log lo riporta solo nelle rimozioni, che non
  ci sono state). Cache totale 359,5 MiB, spazio libero del dispositivo 53,4 GiB. Un file di cache da 95 MB non ha una riga
  «saved» corrispondente: origine non spiegata. `std::filesystem::space` su Android non ha causato crash, ma il valore letto
  non è stato verificato.
- **Limite superato (prefisso comune più lungo)**: il ripristino prende la copia salvata più lunga i cui token esatti sono un prefisso
  del prompt (RAM, poi disco; stesso owner e chiave runtime; confronto token per token). Una copia di n token è lo stato esatto dopo
  quei n token, quindi è valida anche se il messaggio di sistema è cambiato dopo n. Il contesto non viene mai troncato: il resto viene
  decodificato e salvato al nuovo confine. Verificato su host con modello tiny (`prefix-snapshot-llama`, differenza 0) e con i test
  `prefix-snapshot`. Sul telefono: da confermare con il log `Prefix reuse ... reused=` sul turno del grafico.
- **Ordine degli strumenti**: gli strumenti visuali opzionali vanno dopo quelli predefiniti (`NativeToolSchema`), e il blocco grafici
  dell'istruzione di sistema è l'ultimo tra i blocchi. Il conteggio dei token del prefisso condiviso non è misurato sull'host (nessun GGUF
  presente): va letto dal telefono.

## Aggiornamento (21 dicembre 2026): riuso fra turni consecutivi della stessa chat (host)

**Causa.** L'ultimo messaggio utente porta una coda per turno (linee guida di effort, ora del nodo, note di progetto, avvolgimento delle
istruzioni del client; `NativePrompt`, `TurnTail`). Finito il turno il messaggio diventa storia e viene reso senza coda, quindi il prompt
N+1 ripete il prompt N solo fino all'inizio di quella coda.

- Modelli solo attenzione (`partial-kv`): il confronto token per token con troncamento (`PromptCache::reusable`) già riusa tutto fino
  alla coda; restano da decodificare la coda e la risposta precedenti, la nuova domanda e la sua coda (circa 400 token a turno nella prova).
- Modelli ricorrenti o ibridi (`exact-state`, per esempio Qwen3.5): niente troncamento. Lo stato salvato era solo l'istantanea del
  prefisso di sistema e il checkpoint di step, preso a fine prompt, cioè **dopo** la coda. Il turno successivo non lo ha come prefisso,
  quindi riusava solo il prefisso di sistema e rifaceva il prefill di tutta la conversazione a ogni turno.

**Modifica.** Il testo, i ruoli e la resa dei messaggi non cambiano (la coda resta dove era, nessuna perdita di qualità). Un secondo
checkpoint, il checkpoint di turno (`Engine::turn`, `native/step-checkpoint.hpp`), viene preso dove il prompt smette di coincidere con
quello del turno successivo: `NativePrompt.settledTurn` dà l'ultima richiesta come sarà resa nella storia (indice e testo, campi
`settledIndex` e `settledTurn` di `NativeGenerateRequest`), la parte nativa rende il prompt "messaggi fino a quella richiesta, poi una
risposta" con il template reale e prende il prefisso comune. Il prefill si ferma in due punti (turno, step) e poi prosegue
(`prompt-prefill.cpp`). Al ripristino vince il checkpoint che riusa più token (parità: step). Isolamento: stessa chiave per
proprietario e configurazione del checkpoint di step. Memoria: il checkpoint di turno pesa al più metà del tetto di 256 MiB e la
coppia non supera il tetto (altrimenti resta il checkpoint di step); `nativeTrim` lo scarta per primo. Solo `exact-state`.

**Misura (host, Qwen3-0.6B-Q8_0, 8 thread, 6 turni, mediana di 3 ripetizioni; prefisso di sistema 823 token già caldo).** Prompt
generati da `NativePrompt` (`TurnTailDump.kt`), resi dal template del modello, token reali con stati reali (`native/chat-turn-reuse-bench.cpp`).
Le due righe `exact-*` eseguono la politica `exact-state` su un modello solo attenzione: stessa logica e copie di stato reali, ma non
sono numeri di un modello ibrido (nessun GGUF ibrido sull'host).

| Turno | Prompt | exact prima: riusati / prefill / ms | exact dopo: riusati / prefill / ms | partial-kv: riusati / prefill / ms |
| ---: | ---: | --- | --- | --- |
| 1 | 996 | 823 / 173 / 858 | 823 / 173 / 943 | 823 / 173 / 790 |
| 2 | 1248 | 823 / 425 / 1934 | 843 / 405 / 1892 | 843 / 405 / 1770 |
| 3 | 1508 | 823 / 685 / 3077 | 1095 / 413 / 2085 | 1095 / 413 / 1894 |
| 4 | 1760 | 823 / 937 / 4215 | 1355 / 405 / 2155 | 1355 / 405 / 1970 |
| 5 | 2018 | 823 / 1195 / 5451 | 1607 / 411 / 2307 | 1607 / 411 / 2086 |
| 6 | 2267 | 823 / 1444 / 6590 | 1865 / 402 / 2440 | 1865 / 402 / 2086 |
| Totale | | 4859 token, 22,1 s | 2209 token, 11,8 s | 2209 token, 10,6 s |

Dopo la modifica il prefill per turno è costante (circa 400 token) invece di crescere con la chat; il turno 1 costa circa 85 ms in più
per la copia dello stato. Le righe `exact-after` e `partial-kv` riusano esattamente gli stessi token (verificato dal bench).
Non misurato: telefono, modello ibrido reale, costo reale della copia dello stato di un ibrido, qualità invariata a parte
l'uguaglianza dei logit dopo il ripristino (già coperta da `step-checkpoint-llama`).

**Misura sul telefono (21/12/2026, APK con il checkpoint di turno, Qwen3-VL-2B solo attenzione, effort basso, chat nuova, 5 turni brevi).**
Percorso `partial-kv` (il checkpoint di turno non si applica: righe `Turn checkpoint restored` assenti, come atteso; `Step checkpoint skipped:
partial-kv model`). Prefisso di sistema 1614 token.

| Turno | Prompt | Riusati | Prefill (token / ms / t/s) | Decode (token / t/s) |
| ---: | ---: | ---: | --- | --- |
| 1 | 1771 | 1621 | 150 / 2285 / 65,6 | 7 / 9,3 |
| 2 | 1796 | 1622 | 174 / 2613 / 66,6 | 16 / 10,4 |
| 3 | 1828 | 1647 | 181 / 2686 / 67,4 | 12 / 8,9 |
| 4 | 1858 | 1679 | 179 / 2641 / 67,8 | 41 / 8,8 |
| 5 | 1918 | 1709 | 209 / 3115 / 67,1 | 33 / 10,2 |

Il riuso cresce (+30 token circa a turno) e il prefill resta piatto (150-209 token, 2,3-3,1 s; il primo token non è registrato nel log, quel
valore ne è il limite superiore). Risposte coerenti; un turno con strumenti (`mcp.call` su `sensors_read`, `math.calc`) a metà chat funziona;
il turno semplice dopo uno strumentale riusa meno (2070 su 3062, prefill 992) perché chiamata e risultato vengono resi di nuovo nella storia.
Non misurato sul telefono: il ripristino del checkpoint di turno (serve un modello ibrido/ricorrente). Su host i logit dopo il ripristino
sono identici (`step-checkpoint-llama`, `step-checkpoint-turn-llama`). Evidenze: `build/screens-20261221-j/`.

**Limiti.** La risposta del turno precedente e la coda sono sempre decodificate di nuovo: la cache contiene la risposta con il
ragionamento e l'intestazione di generazione, la storia la rende senza ragionamento. Spostare i token con `seq_add` su un modello a
sola attenzione darebbe uno stato che ha letto la coda rimossa, cioè un risultato diverso: non fatto. La cache è per proprietario
(un solo slot): due chat alternate dello stesso utente si sostituiscono.

**Test.** `TurnTailReuseChecks.kt` (sei turni: il prompt N+1 ripete il prompt N prima della richiesta precedente, e questa è resa come
`settledTurn`; turni brevi, note, istruzioni del client, ciclo di strumenti, template a sistema fisso); `step-checkpoint-tests.cpp`
(scelta del checkpoint, punti di arresto, tetto della coppia, righe di log); asserzioni del bench. Per rieseguire: `TurnTailDumpKt`,
poi `build/chat-turn-reuse/bench <modello.gguf> <dump> 3` (ricetta di compilazione nell'intestazione del bench).

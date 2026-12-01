# Limiti automatici e tetto al ragionamento

Richiesta dell'utente (16 ottobre): "ogni volta mi dice response truncated for token limit,
inutilizzabile"; poi: "la lunghezza massima dei token dovrebbe essere calcolata in automatico
per la RAM disponibile".

## Causa misurata sul telefono (Galaxy A52s, 5,4 GB RAM, MiniCPM5 2.6B Q4_K_M)

- MiniCPM5 era caricato con il fallback dell'app: contesto 2048, risposta massima 512.
- Il profilo master usa thinking effort alto: MiniCPM5 ragiona in inglese e spende i 512 token
  dentro `<think>`. La chat dell'utente sul file .MD: `LENGTH`, 2384 caratteri tutti di ragionamento.
- `tools/long-task-eval.py` (tre compiti Work in italiano con controlli automatici, evidenze locali non distribuite):
  con 2048/512 tre su tre `LENGTH` senza risposta; con 8192/4096 Markdown Fourier PASS (1235 token,
  2,3 min) e correzione file PASS (1219 token, 2,6 min, output eseguito nella sandbox corretto);
  parser CSV `LENGTH` a 4096 dopo 10 min, tutto ragionamento: loop letterale ("We need to ensure that
  the code is in a single block." ×261). Con penalità di ripetizione 1,1 il loop sparisce ma il
  ragionamento continua 10 min; con effort medio o altro seed risponde in 2,5–5 min, con codice
  però sintatticamente errato (qualità del modello da 2B, non troncamento).

## Limiti automatici (`core/AutomaticLimits.kt`)

Preset con `automatic: true` (predefinito per i modelli mai configurati; i preset salvati prima
restano manuali). A ogni caricamento: contesto = il più grande tra 8192, 4096 e 2048 (e il limite del
modello, se minore) per cui cache KV (+ pesi se il modello non è già residente) + 512 MiB di margine
stanno nel budget residente o nella RAM misurata per il caricamento streamed. Il minimo è 2048; sotto
di esso nessun contesto automatico viene scelto. Se si ricarica lo stesso modello si accredita la
sua cache F16 già residente (diventa residente alla prima richiesta), così il risultato non oscilla.
La cache KV non la sceglie il preset automatico: il calcolo usa il `kvCache` salvato nel preset (F16 per i preset nuovi, `core/ModelPresets.kt`). Q8_0 o Q4_0 sono scelte manuali del master nel pannello della cache, e restano tali.
Risposta massima = metà contesto; l'altra metà resta per istruzioni, cronologia e strumenti.
Le chiavi client mantengono il proprio tetto. Layout KV sconosciuto → valore legacy 8192,
senza verdetto di fit (vedi sotto).
Misura MiniCPM5: stima 32768/16384 con 2,29 GB liberi; dopo la prima richiesta KV 1,31 GiB
residente, RSS 3,05 GB, 0,95 GB ancora liberi (stima 0,88), nessun lowMemory.
Costo: il nodo azzera la KV a ogni richiesta (isolamento utenti), quindi la cronologia lunga viene
rielaborata a ogni turno (~50 token/s di prefill su MiniCPM5): più contesto = attesa iniziale più lunga.

## Stima KV da metadati (22 novembre 2026)

La cache KV è stimata dai metadati GGUF per le architetture elencate in `KvShapeReader`:
dense (llama, qwen2, qwen2moe, qwen3, qwen3moe, granite, mistral3, smollm3, phi3); a finestra
(gemma2 e gemma3 con finestra, cohere2, limite); MLA (deepseek2); ibride (qwen35, granitehybrid).
Una chiave mancante, incoerente o non supportata dà layout sconosciuto. Le formule sono
verificate da `KvEstimatorChecks`, con valori attesi ricavati dal sorgente di llama.cpp, e da
`HybridHeaderChecks` sugli header GGUF reali di qwen35.

- Il calcolo dei limiti automatici usa la stima del descrittore anche per qwen35 e
  granitehybrid. Il verdetto mostrato nell'interfaccia resta **UNKNOWN per contratto**:
  `UNPROMOTED_ARCHITECTURES` in `ModelMemory.kt` esclude le due architetture finché il
  proprietario non decide altrimenti.
- Architetture non elencate (per esempio gemma3n, llama4, lfm2, jamba): layout sconosciuto.
- Sono stime da formula, non allocazioni misurate. Il confronto con la memoria reale sul
  telefono non è ancora stato fatto.

## Streaming dai pesi (modelli più grandi della RAM)

Il preset ha `streaming`, predefinito falso e modificabile solo dal master. Con lo streaming i
pesi sono letti dallo storage tramite mmap e non contano nel requisito di RAM; restano nel
calcolo il KV, i buffer di calcolo e il margine.

- `AutomaticLimits` non addebita i pesi. Il verdetto è `FITS_WITH_STREAMING` se KV e margine
  entrano, `INSUFFICIENT` altrimenti, UNKNOWN senza metadati KV. L'interfaccia lo mostra come
  lento, con un colore distinto dal rosso.
- Caricamento: `load_mode` mmap senza mlock, prefetch del vendor disattivato dalla patch
  `native/patches/mmap-prefetch-8bb3cf0.patch`, `n_batch` 512 in automatico. Verifica host:
  `StreamingFitChecks`, `StreamingLimitsChecks`, `StreamingPresetChecks`.
- Correzione (22 novembre, host): con lo streaming `use_extra_bufts` è falso. Prima il buffer di
  repack (`CPU_REPACK`) copiava i pesi quantizzati in RAM anonima, quindi lo streaming non
  leggeva dal file per i tipi comuni (Q4_0, Q4_K, Q8_0, IQ4_NL). Ora i pesi restano nel buffer CPU
  mmap-ato. Il requisito di RAM resta coerente: i pesi non sono addebitati solo quando il repack è
  disattivato, cioè sempre in streaming.
- Compromesso: lo streaming perde il vantaggio di velocità del repack. Il caricamento residente
  mantiene il repack attivo e addebita i pesi per intero come RAM anonima.
- Non misurato sul telefono: tok/s, page fault, RSS/PSS, temperatura. La diagnostica del master
  (`runtimeLoad`) mostra i byte per buffer e la residenza (`anonymousWeightBytes` deve essere 0 in
  streaming), da confrontare con la misura reale.

## Aggiornamento 23 novembre: tetto, headroom e scelta del caricamento

Causa misurata sul telefono: caricare OLMoE Q4_0 (3,67 GiB) con circa 835 MiB liberi
ha fatto uccidere l'app dal low-memory killer durante «Loading…». Il limite automatico aveva scelto
31 744 token con cache F16 da 1,3 GB, lasciando meno di 1 GB liberi.

- **Tetto del contesto automatico**: 16384 (`RuntimeLimits.AUTOMATIC_CONTEXT_CAP`; prima 8192). I preset manuali
  mantengono il valore scelto dal master fino al limite del modello e del motore (32768).
- **Nessun headroom extra**: il budget residente (`ResidentBudget`) già
  include la sicurezza; crescere oltre il minimo richiede solo KV e margine dentro lo stesso budget. Con
  MiniCPM5 Q4_K_M (1,56 GB di pesi, KV F16 336 MiB a 8192, margine 512 MiB) e 2141,7 MiB liberi su 5,2 GB
  totali, il budget è 2,6 GB e il contesto risultante è 8192 (≈2,35 GB). La costante `AUTOMATIC_HEADROOM_BYTES` è rimossa.
  Il contesto 2048 con un prompt di sistema e strumenti di circa 1300 token non lasciava spazio: questa è la regressione corretta.
- **Scelta del caricamento** (`core/LoadPlanner.kt`), con la RAM misurata subito prima del caricamento:
  - residente, se la stima entra (automatico: il minimo entra; manuale: verdetto LIKELY_FITS o UNKNOWN);
  - streamed dai pesi, automaticamente se il residente non entra ma lo streaming sì; la UI riceve la nota
    «The model needs more RAM than is free when resident…»; con streaming esplicito nel preset nessuna nota;
  - rifiuto con i MiB liberi e il fabbisogno minimo, se nemmeno lo streaming entra. Il caricamento
    residente con stima negativa non viene più tentato.
- **Doppio controllo**: il piano prima del rilascio del motore attuale evita di scaricare un modello
  inutilmente; il piano dopo il rilascio usa la RAM misurata e nessun credito. Se questo rifiuta,
  il modello precedente viene ricaricato (`ModelSwap`).
- **Marker di caricamento** (`core/LoadMarker.kt`): il nome del file e l'ora di avvio vengono salvati
  con commit prima del caricamento nativo e rimossi alla fine, anche in caso di errore. Se il processo
  termina durante il caricamento, il marker resta. Al riavvio (`core/LoadRecovery.kt`, API 30+) l'uscita
  registrata dopo l'avvio decide: memoria insufficiente (`LOW_MEMORY`, o segnale con importanza di
  servizio o inferiore) non ricarica il file e mostra «…stopped by the system (out of memory)…»; un
  crash lo salta una volta con «…crashed…»; force-stop, aggiornamento o altre cause lo ricaricano. Due
  interruzioni consecutive dello stesso file fermano il ricaricamento automatico. Prima dell'API 30 la
  causa non è nota: il caricamento viene saltato con «…was interrupted…».
- **Ricordo del modello** (`RememberedModel`): anche il ripristino all'avvio registra il modello
  scelto. Prima, un modello solo ripristinato non veniva ricordato, e dopo lo scaricamento la richiesta
  master in attesa non trovava nulla da caricare, senza messaggio.
- **Richiesta master in attesa** (`core/ParkedModelWake.kt`): ogni esito è registrato (tag NodeLLM) o
  restituito alla richiesta: caricamento già in corso, nessun modello ricordato, caricamento fallito.

Verifiche host: `LoadPlanningChecks`, `AutomaticLimitsChecks`, `StreamingLimitsChecks`,
`AutomaticLoadChecks` (fixture; il caso del telefono è residente, vedi sopra) e `RememberedWakeChecks`
(fixture, restore → unload → wake, marker, caricamento rifiutato). Non ancora verificate sul telefono.

## Budget residente e parità UI/caricamento

`MemAvailable` sottostima la RAM che l'app in primo piano può ottenere: il low-memory killer recupera le app in
background. Misure sul telefono da 5,2 GB: MiniCPM5 Q4_K_M (circa 2,4 GB con KV F16 a 8192 e margine) è stato caricato
residente molte volte con circa 1,9–2,0 GB «disponibili»; OLMoE Q4_0 (3,67 GiB) residente ha fatto uccidere l'app.

- **Budget residente** (`core/ResidentBudget.kt`), dal `min(RAM totale × RESIDENT_TOTAL_FRACTION,
  MemAvailable + RECLAIM_ALLOWANCE_BYTES)`, con `RESIDENT_TOTAL_FRACTION = 0.5` e `RECLAIM_ALLOWANCE_BYTES = 1 GiB`
  (valori di partenza, da ritarare con misure). Su 5,2 GB con 1,9 GB liberi il budget è 2,6 GB; con 0,3 GB liberi
  è 1,3 GB. La versione precedente usava il massimo fra RAM libera e quota: così OLMoE (3,67 GiB) risultava
  residente con 1,9 GB liberi e l'app veniva uccisa. Il massimo è stato sostituito dal minimo: la quota è un tetto.
  Il margine di runtime non viene sottratto una seconda volta: ogni requisito lo include già, quindi
  «budget − margine» e «requisito con margine ≤ budget» sono lo stesso confronto.
- **Caricamento streamed**: non usa il budget residente. Resta basato su `MemAvailable` (conservativo), come prima.
- **Credito del modello attivo**: invariato. Un ricaricamento dello stesso modello conta i suoi pesi una volta sola.
- **Stessa regola per la UI**: `ModelMemory.estimate`, `AutomaticLimits.compute`, `KvFormatFilter.evaluate` e
  `LoadPlanner.plan` ricevono la RAM totale (`ModelStorage.totalRam()`) e applicano lo stesso budget. Il verdetto
  «fits / needs streaming / insufficient» mostrato all'utente è quello che il caricamento applica.
  `ModelMemory.assessment()` espone `totalRamBytes` e `ramBudgetBytes`; `ramAvailableBytes` resta la RAM misurata.
- **Layout KV sconosciuto**: il caricamento è residente solo se pesi e margine entrano nel budget
  residente; altrimenti è rifiutato con un messaggio che nomina l'architettura. Lo streaming richiede un layout
  noto, perché il suo verdetto dipende dal KV. Il caso legacy (8192) resta per i modelli piccoli.
- **OLMoE**: `olmoe` è nel gruppo dense di `KvShapeReader` (attenzione piena su ogni layer, come
  `llama-model` olmoe in llama.cpp). Prima il layout era sconosciuto, il verdetto era INSUFFICIENT e il caricamento
  cadeva sul ramo residente. Il percorso dei blocchi `blk.N.` in streaming è generico per tutte le architetture.
- **Verdetto manuale streamed**: il caricamento streamed manuale richiede `FITS_WITH_STREAMING`; `UNKNOWN` è rifiutato.

Casi coperti da `LoadPlanningChecks`, `ResidentBudgetChecks` e `AutomaticLoadChecks` (fixture):
- MiniCPM5 con 1,9 GB liberi su 5,2 GB totali: residente, senza nota.
- OLMoE 3,67 GiB con 800 MiB e con 2,0 GB liberi: streamed con nota, mai residente.
- Modello da 12 GB: streamed con 2,0 GB liberi, rifiutato con 500 MiB liberi (regole di streaming invariate).
- Dispositivo da 3 GB: budget residente uguale alla RAM misurata; MiniCPM5 con 1,9 GB liberi viene streamed.
- Caricamento residente di un modello che il budget accetta ma il runtime rifiuta: messaggio nativo conservato.

Non verificato sul telefono: il valore `0.5` non è ancora misurato con OLMoE e MiniCPM5 nello stesso stato di app.
Con OLMoE e la stessa app il verdetto atteso è «Fits with storage streaming (slow)»; la prova sul telefono è ancora da fare.

**Misura «KV» nel pannello.** Il valore è `kvBufferBytes`, cioè la categoria `context` di
`llama_get_memory_breakdown`: in llama.cpp contiene solo i buffer della cache KV (`llama-kv-cache.cpp`). Per MiniCPM5
(42 layer, 2 KV head, 128/128, F16) la formula dà 43008 byte per token: 336 MiB a 8192 token e 1302 MiB a 31744.
Il valore 1302 MiB della versione precedente coincide con la formula; il valore 1484,1 MiB a 8192 non coincide e non è spiegato dai
dati disponibili (né da un buffer di compute, che è un'altra categoria). L'etichetta resta «KV»; la stima non cambia.
Per verificarlo sul telefono: leggere le righe di `nativeBuffers` a 8192 token e confrontarle con 336 MiB.

## Batch e micro-batch (`core/BatchPlanning.kt`)

Il preset ha `batchSize` (`n_batch`) e `microBatchSize` (`n_ubatch`), impostati solo dal master
nella sezione «Advanced engine settings». 0 significa automatico: 256 residente, 512 in streaming;
il micro-batch automatico è uguale al batch, come prima di questa impostazione. Valori validi:
32–2048, micro-batch non maggiore del batch. Sono parametri di contesto: si applicano al caricamento
successivo.

- La stima RAM non modella i buffer di calcolo oltre il margine fisso (pensato per il batch
  predefinito). Con batch maggiori la stima non li copre: la misura reale è in `runtimeLoad`
  (`computeBytes`), non ancora confrontata sul telefono.

## Thread CPU (`core/ThreadPlanning.kt`)

In automatico, su SoC eterogenei, decode e prefill usano solo i core fuori dal cluster a frequenza
più bassa, senza alcun valore salvato che possa superarlo. Misure del 22 novembre (baseline):
8 thread di decode scendono a 0,18 tok/s e 8 thread di prefill a circa 41 tok/s, contro circa 240
con 4 thread. Un valore manuale oltre i core di prestazione resta valido, ma l'editor mostra un
avviso.

## Autotuning dei thread per modello (`core/Tuning*.kt`, `gateway/AutoTuner.kt`, `gateway/TuningRunner.kt`)

Stato: compilato e verificato su host (selezione, statistiche, cache, gate, coda). Non verificato sul telefono:
il valore di ogni scelta sul dispositivo va misurato prima di dichiararlo.

- **Candidati** (da `TuningCandidates`, dai core prestazionali, mai numeri fissi per device): decode = potenze di due
  sotto i core prestazionali più i core stessi (tetto 8); batch = core e metà dei core. I core LITTLE non entrano mai.
- **Misura**: 1 run di riscaldamento scartato e 3 run misurati per candidato, prompt sintetico di 128 token e 16 token
  di decode. I tempi vengono da `llama_perf_context` (`native/tuning-jni.cpp`), con token sintetici e nessun dato utente.
  Prima fase: decode con batch uguale al candidato; seconda fase: batch con il decode migliore.
- **Scelta**: mediana più alta tra i candidati accettati; un candidato con CV sopra 10% o campioni non finiti è scartato.
  Entro 3% dal migliore vince il numero di thread minore. Nessun candidato accettato significa valori invariati.
- **Gate**: coda con altro lavoro in attesa, soglia termica o budget di 60 s. Lavoro in coda o soglia termica
  fermano la misura e ripristinano i valori correnti; il budget conserva i candidati completi. Soglia termica
  (`core/TuningThermal.kt`, lettura campionata al più ogni 10 s da `NativeTuningHost`): stato PowerManager SEVERE
  o peggiore, headroom termico (`getThermalHeadroom`, API 30+, NaN = non supportato) da 0,95, CPU oltre 85 °C,
  CPU salita di oltre 25 °C rispetto all'inizio della misura. Il motivo compare come `thermal:<status|headroom|cap|rise>`.
  Il limite assoluto è sopra il carico normale del telefono (60–74 °C sotto inferenza), non sotto la temperatura di
  riposo (circa 43 °C). Valori da calibrare sul telefono (`PHONE-perf-3.md`). Il tuner gira come job di controllo sul worker, fuori dal lock del motore: le
  sottomissioni e lo stato restano disponibili durante la misura.
- **Quando parte**: dopo un caricamento con thread automatici e senza risultato valido. Il thread attende la coda
  libera; un job in arrivo fa ritentare dopo 5 s, fino a 20 tentativi.
- **Cache**: `filesDir/tuning/<sha256>.json`, scrittura atomica. La chiave copre fingerprint del dispositivo
  (fingerprint Android, modello, SoC se noto, ABI, SDK, layout dei cluster), `versionCode`, SHA-256 del GGUF,
  backend `cpu`, variante CPU e il pin llama.cpp. Il pin è una costante in `ThreadTuning.LLAMA_PIN`: va aggiornata
  insieme a `.tools/manifest.json`. File illeggibili, schema o intervalli errati vengono ignorati.
- **Effetto sul modello**: con thread automatici e risultato valido, `ModelStorage.threadsOf` usa i valori misurati;
  senza risultato usa il default topologico. Il master può forzare una nuova misura (`POST /api/admin/model/retune`)
  o tornare a thread manuali. Lo stato (misurato, data, motivo di arresto, evidenze) è nello snapshot del nodo.
- **Limiti noti**: la misura è un picco a freddo, non sostenuto; il tetto termico è un gate, non un governor;
  il KV viene svuotato dalla misura, quindi il prefisso della cache di chat viene ricostruito alla richiesta
  successiva. Pagina Modelli del master: riga "Threads" con stato, data della misura o motivo dell'ultimo arresto
  (`threadTuning` dallo snapshot) e pulsante "Re-tune threads" (`POST /api/admin/model/retune`).

## Diagnostica del caricamento (`core/RuntimeLoadSummary.kt`)

Dopo ogni caricamento il master vede in `/api/status` (`runtimeLoad`): variante CPU scelta,
`loadMode` richiesto, avvisi mmap, streaming e repack, batch, byte per tipo di buffer e residenza
(anonima, mmap, default CPU), KV, buffer di calcolo, le righe `model buffer size` di llama.cpp e le
ultime righe trattenute. Le righe provengono da un anello limitato (200) di log llama/ggml filtrati
(`native/log-filter.hpp`): solo avvisi, errori e poche righe INFO di caricamento; nessun prompt o
testo generato. Il riepilogo usa l'API di breakdown di llama quando esiste un contesto; con il
contesto F16 creato al primo uso usa le righe di log.

## Contesto minimo e rifiuto prima del caricamento

- `Limits.fits` è `false` quando nemmeno il contesto minimo (2048, o il massimo del modello se
  inferiore) entra nella RAM libera. Il verdetto non blocca il caricamento: `ModelStorage` tenta
  comunque il contesto minimo, perché i pesi sono mmap riclamabili e `MemAvailable` sottostima la
  memoria usabile. Se il nativo fallisce, `ModelSwap` ricarica il precedente e l'errore dice che la
  stima prevedeva una RAM insufficiente; se riesce, il master vede l'avviso nello stato del modello.
  Se il layout KV è sconosciuto, `fits` è `null`.
- Un GGUF con `context_length` sotto 128 è rifiutato; il contesto automatico non scende sotto 128.
- Ricaricamento: plan → release → load. Il motore precedente viene rilasciato prima del nuovo
  caricamento e ricaricato se il caricamento fallisce. Per lo stesso modello pesi addebitati e
  accreditati si compensano; per un modello diverso i pesi vecchi non sono accreditati, quindi la
  stima è prudente. Verifica host: `ModelSwapChecks`, `AutomaticLimitsChecks`, `ModelStorageChecks`.
  Il picco di RAM durante lo scambio è da misurare sul telefono.

## Tetto al ragionamento (`core/ReasoningBudget.kt`, `native/reasoning-budget.hpp`)

Token di ragionamento ammessi: low 512, medium 1024, high/auto 1536 (ridotti il 16 ottobre dopo un ragionamento che rimuginava 2000+ parole senza agire), sempre lasciando alla risposta
metà dell'output (al massimo 2048). Superato il tetto dentro un blocco `<think>` aperto (anche se
prefillato dal template), il motore inserisce `\n</think>\n\n` tokenizzato dal modello con token
speciali, lo decodifica nella KV e lo fa accettare al sampler, poi il modello risponde. I modelli che
non aprono `<think>` non cambiano; sonde, logits e baseline numerica usano budget 0 (nessun limite).
Valori scelti dalle misure sopra, non validati su altri modelli o compiti.

## Controllo dei loop (`native/loop-guard.hpp`)

Misura: dopo il tetto il modello ha ripetuto quattro righe di commento ~70 volte ciascuna per oltre
20 minuti. Il motore ora riconosce lo stesso blocco di 1–8 righe non vuote ripetuto di seguito (8 volte
una riga, 5 un blocco; almeno 40 caratteri per blocco, così `}` o `],` non contano). Dentro `<think>`
chiude il ragionamento come il tetto; nella risposta si ferma con il nuovo motivo `REPETITION`, mostrato
in chat come "the model kept repeating the same lines" (API compatibili: `length`, `max_tokens`,
`incomplete`). Solo nelle generazioni normali (budget > 0), mai in sonde o baseline.

## Esito sul telefono con limiti automatici + tetto + loop (evidenze locali non distribuite)

Ragionamento alto, contesto 32768/16384 automatico: Markdown Fourier STOP 2,4 min PASS; parser CSV
STOP 4,6 min (prima 20+ min senza risposta; codice eseguito ma test del modello FAIL, qualità del 2B);
correzione file STOP 2,6 min PASS. Batteria fino a 40,6 °C con prove consecutive.

## Chiarire solo quando serve, preservando autonomia (17 ottobre)

Richiesta diretta dell'utente: evitare overthinking, chiedendo una domanda utile
quando manca un dato decisivo, senza diventare un assistente che chiede sempre.
`DeliberationGuidance` aggiunge istruzioni per ogni effort tramite `NativePrompt`:
procedere nelle scelte ordinarie e reversibili, controllare contesto/file/tool
prima di chiedere, non rivalutare indefinitamente una scelta già chiara. Domande
solo per una lacuna che cambia materialmente il risultato, non per un calcolo
difficile o un dettaglio di stile; usare risposte già ricevute. user.ask viene
indicato soltanto se realmente presente negli schemi; altrimenti una domanda
essenziale può apparire nella risposta testuale. Policy e approvazioni invariate.

Non si genera una domanda automaticamente allo scadere di un timer o del cap.
Il budget di ragionamento e il loop guard restano quelli sopra. Non viene
modificato il prompt salvato del master, né l'effort/preset/profilo dell'utente.
Conteggio token e generazione usano la stessa istanza immutabile NativePrompt;
i template che impongono un proprio system non ricevono la nuova guida di sistema.

NativePromptChecks copre tutti gli effort, presenza/assenza user.ask, prompt
personalizzato preservato e bypass fixed-system. `build/hub-autonomy/` contiene
suite host e candidato compilato, non installato perché app non davanti.
`behavior-cases.json` preregistra compiti autonomi e lacune decisive, numero di
domande inutili, risposta/risultato, token, tempo e termica. Non eseguiti: nessuna
riduzione dell'overthinking o aumento di qualità viene dichiarato da test del prompt.

### Lettura dei metadati e ricaricamento

- **Causa del verdetto «Unknown» di OLMoE** (misurata sul telefono e nel GGUF): il file
  `OLMoE-1B-7B-0924-Instruct-Q4_0` ha `olmoe.block_count` 16, `embedding_length` 2048, `attention.head_count` 16 e
  `attention.head_count_kv` 16, senza `attention.key_length` e `value_length`. Come in llama.cpp, la larghezza per testa è
  `embedding / head_count` = 128, quindi il layout KV è noto (16 × 16 × 128 × 2 × 2 byte = 128 KiB per token).
  Il lettore era già corretto, ma il descrittore salvato in `library.json` al download (prima di quella
  versione) non conteneva le dimensioni KV e veniva riusato a ogni caricamento.
- **Correzione**: `ModelRegistry.DESCRIPTOR_VERSION` (2) è salvato con ogni record. Un record con versione inferiore
  viene riletto dal file alla prima lista e salvato; le letture successive non riscrivono la libreria. Un file non
  leggibile conserva il suo record.
- **Verifica host** (`OlmoeHeaderChecks`, `ModelRegistryRefreshChecks`): il set di chiavi reale produce 128/128, 16
  teste, 256 MiB a 2048 token; a 2133,7 MiB liberi su 5,2 GB il verdetto è `FITS_WITH_STREAMING` con nota di streaming.
  Il descrittore vecchio resta rifiutato finché non viene riletto. Non ancora verificato sul telefono.
- **Notifica di caricamento interrotto**: impostata in `ModelStorage.restore()` ed è annullata all'inizio del
  caricamento successivo (`loadNotice = null`), quindi scompare dopo un caricamento riuscito o tentato. Una notifica
  visibile in chat non è stata aggiunta: richiederebbe il canale dei messaggi di sistema della chat; resta nel piano di lavoro non distribuito.

## Aggiornamento tetto a 16384

Motivo: la cache dei prefissi (prefix cache) rende incrementale la maggior parte del prefill
di ogni turno dopo il primo; il costo di un contesto più largo è quindi quasi solo la RAM del KV
e non il tempo di elaborazione ripetuto. Il tetto automatico sale da 8192 a 16384; il
pianificatore RAM resta l'arbitro, e 16384 è nei candidati (`AutomaticLimits.CANDIDATES`):
scende a 8192, 4096 o 2048 se il budget residente non lo copre.

- Misura di riferimento Qwen3.5-2B: KV più stato ricorrente pari a 211 MiB con contesto 16384.
  È una stima del layout del modello, non una misura di RAM totale; la verifica sul telefono
  è riportata nel registro di verifica non distribuito.
- Il caso MiniCPM5 Q4_K_M del 23 novembre (2141,7 MiB liberi su 5,2 GB) resta a 8192: il budget
  non copre 16384 e la regola di RAM non cambia.
- Controlli: `core/AutomaticLimitsChecks.kt` (tetto 16384 con RAM abbondante, regressione MiniCPM5 a 8192).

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
stanno nel budget residente o nella RAM misurata per il caricamento streamed. Il minimo è 2048, o più
alto se le istruzioni del nodo non ci stanno con una risposta utile (vedi sotto); sotto di esso nessun
contesto automatico viene scelto. Se si ricarica lo stesso modello si accredita la
sua cache F16 già residente (diventa residente alla prima richiesta), così il risultato non oscilla.
La cache KV non la sceglie il preset automatico: il calcolo usa il `kvCache` salvato nel preset (F16 per i preset nuovi, `core/ModelPresets.kt`). Q8_0 o Q4_0 sono scelte manuali del master nel pannello della cache, e restano tali.
Risposta massima = metà contesto; l'altra metà resta per istruzioni, cronologia e strumenti.

### Istruzioni del nodo nel contesto (minimo dinamico)

Il prompt fisso (istruzioni di sistema, strumenti, skill; `FixedPromptCount`, stima testuale prima del
caricamento, conteggio esatto con il tokenizer del modello dopo) occupa la finestra a ogni turno. Il minimo
automatico è `AutomaticLimits.minimumContext(fixed)`: 2048, o le istruzioni più un messaggio breve
(`ContextChoice.SHORT_MESSAGE`) e una risposta utile di almeno `AutomaticLimits.MINIMUM_USEFUL_ANSWER`
(512, il cap più basso del ragionamento, `ReasoningBudget.LOWEST_CAP`), arrotondato al passo di 1024.
- La risposta massima non scende sotto ciò che lascia alle istruzioni e al messaggio (`ContextChoice.outputFor`).
  Prima, con 2048 e istruzioni di circa 2800 token, il caricamento automatico sceglieva 2048 con una risposta
  da 1 token e ogni turno veniva rifiutato da `RollingContext` (`ContextWindowOverflow`).
- Se la RAM non basta per quel minimo, il caricamento è rifiutato con i MiB richiesti e la nota «shorten the
  system prompt or choose a smaller model»; se la finestra del modello è più corta delle istruzioni più la
  risposta, il rifiuto nomina la finestra e il prompt.
- Un contesto manuale sotto questa soglia carica come scelto dall'utente, ma la risposta del caricamento
  contiene un avviso (`LoadPlanner.plan`, campo `notice`).
- Stima: il conteggio reale del prompt fisso sul telefono non è ancora misurato con questo percorso; sul
  proxy (Qwen3.5 tokenizer) il prompt di default è 2.821 token (`docs/system-prompt-plan.md`).
  Verifiche host: `InstructionsFloorChecks`, `AutomaticLimitsChecks`, `LoadPlanningChecks`, `ContextChoiceChecks`.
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

- **Tetto del contesto automatico** (superato l'8 dicembre, vedi in fondo): 16384 (`RuntimeLimits.AUTOMATIC_CONTEXT_CAP`; prima 8192). I preset manuali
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

- **Candidati** (da `TuningCandidates`, dai core prestazionali, tetto 4 thread, mai numeri fissi per device): decode =
  il default e il numero inferiore (4, 3); batch = core e metà dei core (4, 2). I core LITTLE non entrano mai.
  Il candidato a 2 thread decode è stato tolto per portare la sweep sotto sei minuti di misura (revisione `CANDIDATE_REVISION` 3).
- **Misura**: 1 run di riscaldamento scartato e 3 run misurati per candidato, prompt sintetico di 128 token e 16 token
  di decode. I tempi vengono da `llama_perf_context` (`native/tuning-jni.cpp`), con token sintetici e nessun dato utente.
  Prima fase: decode con batch uguale al candidato; seconda fase: batch con il decode migliore.
- **Scelta**: mediana più alta tra i candidati accettati; un candidato con CV sopra 10% o campioni non finiti è scartato.
  Entro 3% dal migliore vince il numero di thread minore. Nessun candidato accettato significa valori invariati.
- **Budget**: `TuningPolicy.BUDGET_MILLIS` = 16 bench (4 candidati × 4 run) × 20 s × 125 % = 400 s di tempo misurato
  (le attese di raffreddamento non contano). Il tempo di controllo di `TuningRunner.TIMEOUT_MILLIS` è budget + 4 attese
  da 3 minuti + 60 s. Il budget e la soglia termica di fine run (80 °C, provvisoria dal 16 dicembre 2026) mantengono i candidati completi; un decode con
  almeno due candidati misurati e superati i controlli di plausibilità viene applicato, il prompt no.
- **Gate**: coda con altro lavoro in attesa, soglia termica o budget. Lavoro in coda o soglia termica
  fermano la misura e ripristinano i valori correnti (salvo il decode completo sopra). Soglia termica
  (`core/TuningThermal.kt`, lettura campionata al più ogni 10 s da `NativeTuningHost`): stato PowerManager SEVERE
  o peggiore, headroom termico (`getThermalHeadroom`, API 30+, NaN = non supportato) da 0,95, CPU oltre 85 °C.
  Prima e dopo ogni run si controllano questi limiti assoluti e la CPU di fine run da 80 °C; la salita rispetto
  all'inizio del run è solo diagnostica (`riseC` nel log) e non ferma la misura, perché un sensore di core segue il carico
  e un run su tutti i thread sale di oltre 25 °C già da fermo. Il motivo compare come `thermal:<status|headroom|cap|end>`.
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

## Aggiornamento 8 dicembre: contesto dinamico massimo, streaming dei pesi e messaggio di overflow

Origine: la chat con MiniCPM5-15B-A2.5B rispondeva «The last turn and instructions do not fit in context».
Misurato sul telefono (SM-A528B, `ChatTask` di androidTest, percorso `/api/conversations/runs` come master, strumenti
predefiniti della chat, effort Low): contesto caricato 1024, risposta massima 64, rifiuto in 611 ms prima di ogni
decodifica. Il preset salvato del modello era **manuale** (`automatic: false`, `contextSize: 1024`, streaming attivo,
`maximumTokens` 512): un residuo di prova (`StreamLoadTask` salva proprio 1024 e ripristina il valore precedente), non
un limite del pianificatore. Il preset dell'utente non viene modificato dal codice: la scelta di passare ad Automatic è sua.

Regole attuali (un solo pianificatore, `LoadPlanner`, usato dal caricamento e dall'endpoint `/memory`):

- **Contesto automatico** = il multiplo di 1024 più grande, almeno 2048 e al più il minimo fra lunghezza addestrata del
  modello e tetto del motore (`RuntimeLimits.MAX_CONTEXT`, 32768, che ora coincide con `AUTOMATIC_CONTEXT_CAP`),
  per cui KV + pesi residenti + 512 MiB di margine stanno nel budget. La ricerca è binaria (`AutomaticLimits.largestFitting`),
  non più una lista fissa 16384/8192/4096/2048. Il minimo 2048 e il margine restano: proteggono il dispositivo.
- **Streaming dei pesi**: se i pesi residenti non permettono il massimo, il piano passa allo streaming quando questo dà un
  contesto maggiore (MiniCPM5-15B su 5,2 GB: pesi non residenti, contesto fino a 32768). Eccezione dichiarata: un piano residente
  che raggiunge già `LoadPlanner.RESIDENT_ENOUGH` (8192) token resta residente, perché lo streaming di un modello denso rilegge
  i pesi dalla memoria di massa a ogni token; questa eccezione è una scelta di prestazioni da confermare con l'utente.
  Layout non streamabile: resta residente o viene rifiutato con i numeri.
- **Preset manuale**: valore dell'utente, mai riscritto; sopra il massimo in RAM va in streaming con avviso, oppure viene
  rifiutato con la RAM libera e il fabbisogno minimo.
- **Stima e misura**: il pannello Modelli mostra se l'Automatic gira «in RAM» o «con pesi in streaming» e la ripartizione
  pesi/KV/margine come stima; i valori misurati restano nel riepilogo di caricamento (`loadSummary`).
- **Errore onesto**: `ContextWindowOverflow` ora riporta finestra, riserva di output, token di istruzioni+strumenti+skill e
  del solo ultimo messaggio (`RollingContext.explained`).
- Non misurato sul telefono: contesti oltre 16384 (buffer di calcolo e KV a 32768); il margine di 512 MiB è una stima.
- Controlli: `core/PlannerScopeChecks.kt` (modello piccolo in RAM al massimo, MoE in streaming a 32768, denso più grande
  della RAM in streaming, regola unica, manuale oltre il massimo), `AutomaticLimitsChecks.kt`, `LoadPlanningChecks.kt`,
  `RollingChecks.kt` (messaggio di overflow).

## Aggiornamento 8 dicembre (sera): lo slider del contesto accanto a Carica

Decisione dell'utente: il contesto lo sceglie l'utente; il **posizionamento** dei pesi (in RAM o in streaming dalla memoria di
massa) è sempre automatico per il contesto scelto. Solo il master vede lo slider (pagina Modelli, riga del modello non caricato);
i client leggono il contesto corrente del modello in sola lettura.

- **Intervallo** (`core/ContextChoice.kt`): estremo basso = prompt fisso (istruzioni nodo + skill + schemi degli strumenti della
  chat predefinita, stimato dal testo reale con `FixedPrompt`, circa 1200 token) + 256 token di risposta + 128 per un messaggio
  breve, arrotondato per eccesso a 1024; il motivo è nel tooltip e sotto lo slider. Estremo alto = lunghezza addestrata del modello
  (`n_ctx_train`; vedi la sezione del 9 dicembre: il vecchio tetto 32768 era una nostra costante e non è più un limite dello slider).
  Passi di 512 sotto 4096, di 1024 fino a 32768, di 4096 fino a 131072, di 16384 oltre. Il prompt fisso prima del caricamento è una stima (il tokenizer serve il modello
  caricato); `RollingContext` riporta il conteggio esatto in caso di overflow.
- **Posizione iniziale**: il valore salvato nel preset manuale del modello; altrimenti la finestra più grande che tiene tutti i pesi
  in RAM; se già il minimo richiede streaming, la più grande finestra eseguibile (KV entro il budget con pesi in streaming).
- **Anteprima mentre si trascina**: `GET /api/admin/models/{id}/context-choice` (solo master) restituisce una riga per passo; ogni riga
  è `LoadPlanner.plan` per quella finestra con lo stesso KV del caricamento: «All in RAM», «Streaming from storage — slower» o
  «Cannot run at this size» (Carica disabilitato, con il motivo: KV più margine oltre la RAM anche con pesi in streaming). Pesi in RAM,
  pesi in streaming, KV, margine e budget sono stime; dopo il caricamento la riga mostra i valori misurati (buffer del motore,
  modalità del loader).
- **Caricare**: con lo slider mosso (o preset già manuale) `POST /load {contextSize}` salva il valore come contesto manuale del
  preset e carica quella finestra; il pianificatore decide la posizione dei pesi. Lo slider intatto su un preset Automatic carica
  come prima. `RESIDENT_ENOUGH` resta solo nella modalità Automatic (scelta del contesto automatico), non per i contesti scelti.
- **Riserva di risposta**: la risposta automatica resta metà finestra, ma mai oltre `finestra − prompt fisso − 128`
  (`ContextChoice.withReservedOutput`); al minimo restano almeno 256 token. Si riduce la risposta, mai il prompt fisso.
- **Residuo di prova**: `StreamLoadTask` registra su disco il preset originale prima di sostituirlo (`StreamLoadRestore`); un run
  interrotto viene annullato dal run successivo.
- Controlli: `core/ContextChoiceChecks.kt` (intervallo, passi, default per denso piccolo / MoE / denso oltre la RAM, righe = piano
  del caricatore, riserva ≥ 256), `gateway/ContextChoiceRouteChecks.kt`, `test-fixtures/.../ContextChoiceChecks.kt` (repository e
  loader reali con stand-in), `tools/model_context_checks.mjs`, `tools/model_library_checks.mjs`.

## Aggiornamento 9 dicembre: massimo = n_ctx_train, riga compatta, modello caricato, conteggio reale

**Tetto 32768 rimosso dallo slider.** `RuntimeLimits.MAX_CONTEXT` era una costante nostra, non un limite di llama.cpp. Dove bloccava:
`RuntimeLimits` (e `MAX_OUTPUT = MAX_CONTEXT - 1`), `ModelPresets`/`SamplingSettings` (validazione del preset), `ModelMemory` (stima e ricerca
binaria del contesto massimo), `KvFormatFilter`, `ContextChoice`, `ModelAdminRoutes` (memory/kv-formats/estimate), `WorkspaceMessage`,
`SamplingJson`, `native/bridge.cpp:34` (validazione della richiesta di caricamento) e i campi del preset in `web/model-preset.js` e
`web/model-cache.js`. Controllati i punti che avrebbero potuto avere dimensioni fisse: nel nativo i buffer sono dimensionati da llama.cpp
(`n_ctx` uint32, KV a 64 bit), nessun indice a 16 bit, nessun buffer a dimensione fissa legata al contesto, gli snapshot del prefisso
salvano solo i token usati; i byte di KV sono `Long` in `KvLayout`/`ModelDescriptor.kvBytes` (verificato con 1M token, oltre `Int.MAX_VALUE`).
Ora `MAX_CONTEXT = 1 048 576` è solo un tetto di sanità (sopra ogni lunghezza pubblicata); `AUTOMATIC_CONTEXT_CAP` resta 32768
(il preset Automatic non cambia comportamento). Lo slider arriva a `n_ctx_train` (131072 per MiniCPM5 a 128K); senza lunghezza dichiarata
nel GGUF si assume 32768 e l'interfaccia lo dice. Le righe il cui KV (più pesi in streaming e margine 512 MiB) supera la RAM sono
«Cannot run», con il motivo in MiB. Il limite di output delle richieste API sale con il tetto (prima 32767): un client resta comunque
limitato dal tetto della propria chiave. Non misurato: l'effetto di contesti oltre 16384 sui buffer di calcolo (il margine di 512 MiB è una stima).

**Riga compatta.** Sotto ogni modello una sola riga («Context 16K · All in RAM», «· Streaming — slower», «· Cannot run»); toccandola si
apre lo slider con la lettura esatta, le etichette compatte agli estremi (2K … 128K), due righe di anteprima (pesi in RAM / in streaming;
KV, margine, budget, risposta) e il pulsante «i» con la spiegazione (minimo, massimo, stime). Passi: 512, 1K, 4K, 16K; al massimo ~120 posizioni a 1M.

**Modello caricato.** Stessa riga e stesso slider; il pulsante è «Reload» e applica il nuovo contesto (solo master); la posizione iniziale è
il contesto in uso. Resta la riga «Measured after load: …».

**Prompt fisso.** Per il modello caricato il prompt reale (template, istruzioni, skill, schemi degli strumenti) è tokenizzato con il
tokenizer del modello tramite il percorso `promptTokens` esistente (coda globale, corsia master) e messo in cache per modello e contenuto;
per i modelli non caricati resta la stima da testo, etichettata «estimated from the text». Dentro un caricamento (worker occupato) si usa
solo un conteggio già in cache.

## Aggiornamento 9 dicembre: riserva KV dei modelli densi in streaming

Misura sul telefono (SM-A528B, percorso chat del master): MiniCPM5-2B Q4_K_M (1,56 GB, denso) con contesto manuale 31744
veniva caricato con il ring a blocchi (`BLOCK_STREAM`, budget 1020 MiB) a 1,0 token/s, contro 8,5 token/s con i pesi nella
page cache. Causa: `StreamingReserve` sottraeva dalla RAM libera il KV dell'intero contesto (1302 MiB) più il margine, anche
se i buffer KV sono mappati in modo pigro e una chat tocca poche migliaia di posizioni. Ora un modello denso riserva il KV di
al più `WORKING_WINDOW` (8192) posizioni; le miscele di esperti mantengono la riserva piena.
Con la stessa richiesta il caricatore sceglie `PLAIN_MMAP` (budget 2042 MiB) e la decodifica torna a 8,5 token/s. La scelta
del contesto da parte dell'utente non cambia. Resta aperto: un modello denso da 2,7 GB (Qwen3.5-4B) non entra in nessun piano
residente con 3,4 GB liberi (limite 50% della RAM totale) e resta in streaming a 0,7 token/s.

## Aggiornamento 9 dicembre: collocazione dei pesi dei modelli densi (page cache o ring a blocchi)

Domanda: un modello denso che supera di poco il budget residente deve usare il ring a blocchi (`BLOCK_STREAM`) o la mappatura del
file (`PLAIN_MMAP`, pesi nella page cache, evitabili dal kernel)? Misure sul telefono (SM-A528B, 5,4 GB di RAM, percorso app con
`PlacementTask` di test, 32 token greedy, prompt di ~600 token, backup verificato prima di ogni prova, nessun evento
`am_kill` di lmkd; i modi forzati passano da `PlacementOverride`, solo test). I «MiB liberi» sono MemAvailable prima del caricamento.

Qwen3.5-4B Q4_K_M (2604 MiB, la riserva che l'app invia è 971 MiB), contesto 32768, decodifica a caldo / prefill (token/s):

| MiB liberi | `BLOCK_STREAM` | `PLAIN_MMAP` | `PLAIN_MMAP` + lettura anticipata |
| --- | --- | --- | --- |
| 3615 / 3488 / 3412 (nessuna zavorra) | 0,94 / 14 | **5,8** / 13 (1ª run a freddo 2,2) | 3,9 a freddo, 5,5 / 12 |
| 3333 (zavorra casuale) | n.m. | n.m. | 2,0–2,3 / 12 |
| 3253 / 3143 | 0,81 / 12 (3253, zavorra comprimibile) | n.m. | 0,4–0,6 / 12 (3143) |
| 2993 / 2915 / 2855 | 0,67 (2993, compr.) | 0,18 (2855, compr.) | 0,40 (2915) |
| 2768 / 2741 / 2705 | 0,57 (2768, compr.) | 0,18 (2705, compr.) | 0,20 (2741) |

(compr. = zavorra comprimibile: per `PLAIN_MMAP` e ring è già una condizione sfavorevole, perché zram può solo restituire memoria; n.m. = non misurato.)
Qwen3-4B Q8_0 (4082 MiB, più della RAM libera, 3510 MiB): ring 0,27 / 16; `PLAIN_MMAP` 0,12 / 14 (≈300 000 major fault per prova).
Il testo greedy è identico fra i tre modi (hash dell'uscita uguali su Qwen3.5-4B e Qwen3-4B): cambia dove vivono i pesi, non il kernel
di calcolo (nessuno dei due usa il repack). MiniCPM5-2B Q4_K_M (1,56 GB, ci sta residente): `RESIDENT` con repack prefill 46–50 /
decodifica 10,2; `PLAIN_MMAP` prefill 23 / decodifica 9,5. Il repack raddoppia il prefill, ma le sue matrici sono copie anonime
(`use_extra_bufts` sposta i tensori in un buffer diverso da quello mappato, llama-model.cpp: solo il buffer CPU predefinito usa
`buffer_from_host_ptr`), quindi non esiste «repack + page cache»; il testo del `RESIDENT` differisce da quello non repackato (kernel diversi).

Un `PLAIN_MMAP` a caldo è 6 volte il ring quando i pesi ci stanno, ma sotto il punto di incrocio il kernel rilegge i pesi a ogni
token e il ring (che legge in blocco e in sequenza) vince di 2–3 volte. Un test con zavorra *comprimibile* (zram) risultava
ingannevolmente favorevole (la zavorra veniva compressa e la memoria tornava libera): i numeri validi sono solo quelli con zavorra casuale.

**Politica (`native/placement.hpp`, chiamata da `open_streamed_weights`).** Un modello denso (nessun tensore `_exps`) va in
`PLAIN_MMAP` quando `pesi <= RAM libera - riserva (KV della finestra di lavoro + margine) + 256 MiB`; altrimenti resta il ring
a blocchi come prima. Il credito di 256 MiB sta dentro l'incrocio misurato (circa 330 MiB sotto i pesi) e compensa la stima KV
conservativa dell'app per i modelli ibridi (459 MiB contro 96 MiB allocati). Quando sceglie la page cache la mappatura viene
letta in anticipo (`MAP_POPULATE`, una lettura sequenziale al posto di ~400 000 fault da 4 KiB a freddo: prima run a freddo 3,9
contro 2,2 token/s, carico +4 s). Le miscele di esperti (`EXPERT_MAP`) non cambiano. Il tetto residente del 50% della RAM
totale (`ResidentBudget`) resta: Qwen3.5-4B residente richiederebbe ~3,6 GB anonimi su 3,6 GB liberi (nessun margine contro lmkd, già
costato un'uccisione dell'app con OLMoE) e la prova non è stata tentata; la page cache recupera la decodifica (5,8 contro 0,94)
ma non il prefill del repack.

**Finestra KV dei modelli densi (8192).** Resta. Se l'utente riempie davvero 32K, le pagine KV toccate crescono oltre la riserva: con
`PLAIN_MMAP` il kernel espelle prima le pagine dei pesi (più lento, non fatale); i pesi anonimi del ring/residente sono protetti da
`KvGrowthGuard` (`native/kv-growth-guard.hpp`), che ferma la generazione con `LOW_MEMORY` prima che la RAM libera scenda sotto 256 MiB.
Verifica della politica automatica sul telefono (percorso app, APK `da82bcef`): 3638 MiB liberi -> `PLAIN_MMAP` + lettura anticipata, 5,7 token/s già alla prima run; 3361 MiB -> `PLAIN_MMAP` 3,2–4,6; 3158 MiB (zavorra casuale) -> `BLOCK_STREAM` 0,77; Qwen3-4B Q8_0 -> `BLOCK_STREAM` 0,29. Testo greedy identico in tutti i casi.
Test host: `native/placement-tests.cpp` (numeri del telefono), `StreamingReserveChecks`. Prove complete in `build/x10/placement/`.

## Aggiornamento 9 dicembre: modelli ciclici (Nanbeige4.3-3B, `num_loops` = 2)

Nanbeige4.3-3B (Q4_K_M, 2,60 GiB, `Nanbeige/Nanbeige4.3-3B-GGUF`, Apache-2.0) esegue i 22 blocchi due volte per token con gli
stessi pesi, ognuno con la propria KV: la KV copre `block_count * num_loops` = 44 strati (`KvShapeReader`, 180 KiB per token in F16).
Il ring a blocchi percorre i blocchi una volta e in ordine, quindi un grafo ciclico lo rifiuta (`Streaming marker 22 arrived out of
order`): il caricatore sceglie sempre la mappatura del file (`PLAIN_MMAP`, `graph_repeats_blocks`) e il piano Kotlin addebita il file
intero senza margine del ring (`StreamLayout.from(..., repeatsBlocks)`). Sul telefono (5,4 GB) servono circa 3524 MiB liberi per
contesto 2048: carica solo se MemAvailable li raggiunge (3316-3541 MiB nelle prove). Misure complete in `build/x10/nanbeige/REPORT.txt`.

## Aggiornamento 10 dicembre: una sola regola di RAM per verdetti, slider, limiti automatici e caricatore

Prima di questa revisione il margine di calcolo era 512 MiB fissi (`RUNTIME_MARGIN_BYTES`) e i pesi dei modelli densi venivano addebitati
interi come RAM anonima anche quando il caricatore li lascia nella page cache. Verifica sul telefono (`RamAuditTask`, modalità `ramaudit`,
16 caricamenti su 9 modelli; prove grezze in `build/x10/ram-audit/`): buffer di calcolo misurato 24..565 MiB; falsi negativi (Qwen3.5-4B
«INSUFFICIENT» ma in esecuzione mappato, Nanbeige «IMPOSSIBLE» a 4096 ma in esecuzione); con il ring a blocchi (Qwen3-4B Q8_0) la RAM libera
scendeva a 1018 MiB. Ora `MemoryNeed` (core) è l'unica regola; la usano `ModelMemory` (verdetto e tetto dello slider), `ContextChoice`,
`AutomaticLimits`, `LoadPlanner`, `KvAuto` e `StreamingReserve` (riserva inviata al caricatore).

**Buffer di calcolo (`ComputeBuffer`).** Dai metadati GGUF (teste di attenzione H, embedding E, vocabolario V), dal micro-batch u e dal contesto C
(arrotondato a 256):

`calcolo = max(32 MiB, 1,10 * (4*u*(H+1)*C + 40*u*E + 24*V) + 8 MiB)`

Il termine `4*u*(H+1)*C` (punteggi KQ f32 di uno strato più la maschera) è esatto su tutti i punti misurati; il termine `40*u*E` è l'inviluppo
(4,7..9,5 float per elemento di embedding) delle attivazioni di un micro-batch, `24*V` le righe di logit (`n_outputs_max` = 4). Il margine 10% + 8 MiB e il
pavimento di 32 MiB (SmolLM2-135M misura 24 MiB) tengono la stima sempre sopra il misurato; la stima non scende con l'attenzione flash (che ha bisogno di meno).
Micro-batch usato: 256 (caricamento residente), 512 (mappato e miscele), nel ring a blocchi la scelta del caricatore (`choose_streamed_ubatch`, specchiata in
`ComputeBuffer.streamedMicroBatch`: 928 per Qwen3-4B a 2048). Se i metadati non danno teste o embedding resta il valore fisso di 512 MiB. Un micro-batch
manuale del preset non entra ancora nella stima (si assume l'automatico).

| Modello | u | C | misurato MiB | stima MiB |
| --- | --- | --- | --- | --- |
| SmolLM2-135M | 256 | 2048 / 8192 | 23,8 / 83,8 | 37 / 103 |
| Qwen3.5-2B, Bonsai-2B | 256 | 2048 / 8192 | 33,0 / 87,0 | 51 / 111 |
| MiniCPM5-2B | 256 | 2048 / 8192 | 46,5 / 148,5 | 69 / 181 |
| Qwen3.5-4B | 512 | 2048 / 8192 | 121,0 / 325,0 | 142 / 366 |
| Nanbeige4.3-3B | 512 | 2048 / 4096 | 254,0 / 450,0 | 294 / 510 |
| Qwen3-4B Q8_0 (ring) | 928 | 2048 | 320,8 | 378 |
| OLMoE | 512 | 2048 | 100,0 | 130 |
| MiniCPM5-15B | 512 | 2048 / 8192 | 169,0 / 565,0 | 200 / 636 |

`ComputeBufferChecks` verifica che nessun punto sia sotto il misurato né oltre il doppio.

**Collocazione dei pesi (`MemoryNeed.streamed`, `PageCachePlan`).** `PageCachePlan` specchia `dense_page_cache_plan` di `native/placement.hpp`
(credito `kPageCacheCreditBytes` 256 MiB). Un modello denso non residente è giudicato MAPPATO quando `pesi <= MemAvailable - riserva + 256 MiB`
(riserva = KV della finestra di lavoro 8192 + buffer di calcolo a micro-batch 512): si addebitano la riserva e i pesi meno il credito, non il file intero
come RAM anonima; la RAM anonima nel caso peggiore (KV completa + calcolo + 128 MiB di processo) deve comunque stare nella RAM libera. Altrimenti RING
(prefisso residente + anello + margine 1 GiB, KV intera, calcolo al micro-batch del ring); le miscele di esperti restano a mappatura degli esperti
(non-esperti anonimi + 512 MiB); un grafo ciclico (Nanbeige) è sempre mappato. Ogni requisito in streaming (e la riserva inviata al caricatore) include 128 MiB di scarto (`STREAM_SLACK_BYTES`): MemAvailable cambia di circa 100 MiB tra anteprima e caricamento, e senza scarto una finestra offerta poteva diventare un rifiuto o passare al ring. Il verdetto dice «fits, mapped from storage (slower)» (mappato),
«fits in RAM» (residente) o «fits, streamed from storage in blocks» (ring); il codice `FITS_WITH_STREAMING` resta, con `placement` nel JSON.
`native/placement-vectors.txt` (240 casi più costanti) è letto da `native/placement-tests.cpp` e da `PageCachePlanChecks`: le due implementazioni
devono dare la stessa tabella, credito compreso. `StreamingReserve.nativeBytes` riceve la MemAvailable letta nel telefono e invia la riserva del
collocamento che il verdetto sceglie (mappato 512, ring la più grande), così caricatore e interfaccia decidono con gli stessi numeri.

**Ring a blocchi: pavimento di RAM libera.** Il prefisso residente riempiva la RAM libera meno margine 512 MiB. Ora un modello denso usa
`kBlockRingMarginBytes` = 1 GiB (`StreamLayout.RING_MARGIN_BYTES`): se la riserva copre KV e calcolo, MemAvailable resta sopra 1 GiB dopo il caricamento e la
generazione; le miscele mantengono 512 MiB (la mappatura degli esperti non riempie nulla). Il piano è quindi deterministico (non dipende dal riempimento).

**Qwen3-VL.** `qwen3vl` (attenzione densa con norma q/k su ogni strato, torre visiva nel file proiettore) è ora in `KvShapeReader`: Qwen3-VL-2B ha KV
224 MiB a 2048 e un tetto di contesto reale invece di 262144. Gli altri modelli della libreria (llama, qwen35, minicpm5_moe, nanbeige, olmoe, qwen3) erano già coperti.

Le registrazioni della libreria passano alla versione 9 del descrittore (teste di attenzione, vocabolario, byte dei tensori, grafo ciclico): al primo avvio il
registro rilegge le intestazioni (nessun peso viene toccato).

**Slider = Load.** `ContextChoice.table` ferma le righe all'ultima finestra che il caricatore accetta ora (`maximum`, con motivo «largest window the free RAM allows»);
il tetto esatto (`MemoryVerdict.largestContext`) è l'unione di tre prefissi monotoni (residente, mappato finché vale il test della page cache, ring dove la mappatura è rifiutata),
perché una ricerca binaria sul predicato unito si fermava in un buco. `RamRuleChecks` prova su 7 modelli e 6 livelli di RAM libera (798 finestre) che ogni finestra offerta
passa dal `LoadPlanner`, la successiva no, il piano automatico resta entro il tetto e il tetto del verdetto cade fra l'ultimo passo e il successivo.

**Misure sul telefono (SM-A528B, 5,36 GiB, MemAvailable 3,0-3,4 GiB, 10 dicembre).** Per ogni modello della libreria la finestra massima dello slider
è stata caricata con generazione (stesso testo al secondo turno). Il massimo dipende dalla RAM libera al momento.

| Modello | Massimo slider | Piazzamento | Esito |
|---|---|---|---|
| SmolLM2-135M | 8192 | residente | carica, genera |
| Ternary-Bonsai-2B | 94208 | residente | carica, genera |
| Qwen3.5-2B Q4 / Q6 | 77824 / 69632 | residente | carica, genera |
| MiniCPM5-2B | 30720 | residente | carica, genera |
| Qwen3-VL-2B | 18432-21504 | mappato | carica; con proiettore l'app carica 6144 (avviso) e il proiettore si attacca |
| Qwen3.5-4B | 14336 | ring oltre il limite della mappatura, mappato a 2048-8192 | carica, genera |
| Nanbeige4.3-3B (grafo ciclico) | 9216 | mappato | carica e genera a 2048, 4096 e 9216; MemAvailable resta 3,07 GiB |
| Qwen3-4B Q8 | 4096 | ring | carica, genera; MemAvailable dopo il carico 2,2 GiB (soglia 1 GiB) |
| OLMoE-1B-7B | 4096 | mappato (esperti) | carica, genera |
| MiniCPM5-15B-A2.5B | 16384 | mappato (esperti) | carica, genera |

Un grafo ciclico è sempre mappato dal caricatore: i pesi sono page cache evictabile, quindi la stima carica solo KV, buffer di calcolo e scarto
(prima caricava anche i pesi e rifiutava Nanbeige a 3,1 GiB liberi, che invece carica). Con un proiettore associato il piano è solo residente
(`LoadPlanner.residentPlan`): la finestra è scelta con il proiettore riservato, altrimenti si carica solo testo con un avviso. L'impostazione predefinita
dello slider preferisce l'ultima finestra mappata al ring a blocchi.
Le velocità end-to-end (prefill di circa 760 token incluso) sono 0,1-0,2 tok/s per i modelli mappati o ring e 0,5-0,7 tok/s per i residenti grandi:
non sono velocità di decodifica pura. Non è stato misurato il confronto di decodifica del ring prima e dopo il margine di 1 GiB.

### Anteprima con un altro modello residente: un solo credito per anteprima e Load (10 dicembre, sera)

Difetto della release 1.2.0 (prova sul telefono, Qwen3.5-2B residente a 32768, slider di Nanbeige4.3-3B fino a 15K): il Load pianificava 15360, rilasciava il
modello e rifiutava con «3277 MiB free, and the smallest context needs about 773 MiB». Cause, misurate sul telefono (`SliderLoadTask`, argomento `first`):

1. **Credito troppo alto.** Il credito del motore da rilasciare usava `kvBufferBytes` (KV allocata, 32768 token) e `weightsBufferBytes` (2,36 GiB: somma dei buffer,
   copie riordinate incluse) mentre il rilascio restituisce pesi del modello (`modelTensorBytes`) + buffer di calcolo + KV *scritta* (`kvResidentBytes`; la KV è
   committata pigramente). Credito 2438 MiB contro 1509 MiB realmente liberati (1932 -> 3441 MiB di MemAvailable). Ora `ModelStorage.releasableWeights/releasableKv`
   (min dei due totali dei pesi, KV scritta + calcolo): 1532 MiB contro 1515 MiB liberati.
2. **Tetto del budget residente applicato prima del credito.** L'anteprima calcolava `min(50% RAM, libera + 1 GiB) + credito`, il Load dopo il rilascio
   `min(50% RAM, libera + credito + 1 GiB)`: ora `ResidentBudget.bytes(available, total, credit)` somma il credito prima del tetto in tutti i percorsi.
3. **Ricarica dello stesso modello.** Credito = pesi + KV e pesi addebitati di nuovo (`Loaded.chargedWeights`), come dopo il rilascio.
4. **Messaggio.** `LoadPlanner.refusal` nomina la finestra rifiutata e la RAM libera necessaria (`MemoryNeed.freeNeeded`, ricerca sulla stessa regola di
   `MemoryVerdict`, arrotondata per eccesso); la cifra compare solo se supera la RAM libera, quindi non si contraddice più.
5. Un solo helper `ModelStorage.releaseCredit(id)` per library/memory, stima Hugging Face, `savePreset`, KvFormatFilter (anteprima e pianificazione prima del rilascio);
   il micro-batch esplicito del preset entra in KV e buffer di calcolo (`ModelDescriptor.forPreset`, `MemoryNeed` usa il micro-batch del collocamento);
   `KvShapeReader` replica per ciclo gli array per blocco dei grafi ciclici.

`ReleaseSwapChecks` (anteprima con modello attivo -> rilascio esatto -> piano; 3770 finestre, residente, mappato denso, ciclico, ring, miscela, coppia visione) e
`LoadCreditChecks` sono nell'elenco di `tools/kotlin-checks.txt`. Non fatti: termine del two-pass head (richiede la presenza dell'head legata nel descrittore) e
lettura unica di MemAvailable passata al caricatore nativo (richiede una modifica JNI).

Prova sul telefono col percorso dell'interfaccia (`POST /api/admin/models/<id>/load` con la finestra massima della riga dello slider, Qwen3.5-2B residente prima,
`build/x10/ram-fix2/REPORT2.txt`): Nanbeige 11264, Qwen3.5-4B 18432, Qwen3-VL-2B 6144 con proiettore (slider 20480), MiniCPM5-15B 19456, Qwen3-4B Q8 7168,
MiniCPM5-2B 36864, OLMoE 4096, Bonsai-2B 94208, Qwen3.5-2B Q6 94208: tutti caricano.

## Aggiornamento 17 dicembre: modello di parlato residente nella RAM di pianificazione

- Il modello di parlato selezionato resta caricato dopo la prima trascrizione (`SpeechEngineHolder`), quindi la sua stima
  (`SpeechMemory`, ESTIMATE) è sottratta alla RAM libera che i limiti automatici e i verdetti del modello di chat confrontano:
  `ModelStorage.planningRam()` = RAM disponibile − stima residente, con limite a zero. Nessuna selezione: nessuna sottrazione.
- Restano sulla RAM disponibile misurata: il verdetto del modello di parlato, la scelta GPU, l'avviso di memoria bassa e il caricamento
  del modello di immagine.
- Verificato su host: `SpeechModelChecks` (stima residente, aritmetica con limite a zero, forma dello stato). Non verificato sul telefono.

## Aggiornamento 17 dicembre: residenza del modello di parlato ("Keep speech models loaded")

- Il master sceglie `automatic` (predefinito), `always` o `on_demand` (Amministrazione > Dispositivo di inferenza > Modelli di parlato).
  Il verdetto di `automatic` usa la stessa riserva di sicurezza dei limiti automatici (`RuntimeLimits.RUNTIME_MARGIN_BYTES`, 512 MB):
  `RAM disponibile − pesi del modello principale (solo se non ancora caricato) − stima del modello di parlato − 512 MB >= 0`.
  La RAM disponibile è misurata; la stima del parlato è ESTIMATE (`SpeechMemory`), non una misura.
- Con il verdetto positivo il modello di parlato resta in RAM dopo l'uso (nessuno scaricamento per inattività); altrimenti vale lo
  scaricamento dopo 5 minuti. `always` non scarica mai, anche quando il piano dice che non entra: lo stato lo dichiara.
- Status: `speechModel.residencyMode` e `speechModel.residencyDecision` (`keepLoaded`, `fits`, `marginLeftBytes`, `reason`).
- Verificato su host: `SpeechResidencyPolicyChecks` (modalità, confine del margine, riserva del modello principale, RAM sconosciuta) e
  i casi di `SpeechResidencyChecks`. Non verificato sul telefono: la stima va misurata sul dispositivo prima di fidarsi del verdetto.


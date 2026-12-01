# KV cache, RAM and truncated responses

Authorized15 October2026: read the master's own chat history, diagnose token
exhaustion, configure KV precision and explain RAM use. Initial read-only audit:
9 chats/60 messages,3 LENGTH responses. One Fourier request reserved512 output
tokens with2048 context; two Limite greetings spent2048 tokens in reasoning.
These are different failures: a larger cache cannot make a specialist model
appropriate for general chat. Raw snapshots are private600 files under
build/kv-cache/chat-audit; no conversation text is copied into public reports.

## Implementation plan

- Preserve saved presets and F16 defaults. Add master-only per-model
  F16/Q8_0/Q4_0 controls, checked against metadata and actual CPU runtime.
  Quantized V requires Flash Attention; reject unsupported loads, never silently
  substitute another format. Model weights remain unchanged.
- Calculate GGML block overhead, context padding and sliding-window cells.
  Preview weights/KV/runtime allowance/free RAM and a bounded context ceiling
  while editing. Output tokens share the same context, not a second allocation.
  Never equate file size or virtual buffers with resident RAM.
- Show immutable engine-buffer snapshots and Android process PSS separately.
  Status must not wait for the generation monitor. Isolate the pinned
  llama-ext.h staging API inside the native memory adapter.
- Explicit Continue for the latest LENGTH response. No automatic retry, extra
  budget, preset changes or replay of tools. Incomplete reasoning stays out of
  future prompts according to the existing context rules.

## Design plan and review

Existing mineral/spruce palette:
#eff4f1, #fffdf6, #173330, #00645b, #984321, #485b1b, existing dark equivalents,
Bricolage headings and system-font data. Left aligned; one allocation table
with a native meter, precision and context adjacent. Measured buffers beside
the loaded model, estimates in its preset. Review: a generic grid of memory
cards would duplicate Status and hide allocation versus PSS. Use compact rows
and explicit source labels instead; no new navigation page.

## Validation required

Core/API legacy presets, block arithmetic, padding, shapes, overflow, unknown
metadata, context limits, native-only access and malformed input tests.
Preview races/failures, continuation eligibility and context/no-replay tests.
Host/build/lint, target formats and allocations, numerical error against a
same-build F16 control (not a replacement golden baseline), UI/LAN and final
profile/model/all-preset preservation. Quantization can change logits/quality;
no calibration/training is needed. No general speed/quality gain is assumed.
Historical zero-error CPU comparison remains separately documented as FAIL;
existing baseline artifacts must not be rewritten.

Reference only: pinned Unsloth Studio separates cache_type_kv from context
planning. No AGPL implementation is copied. This node uses its CPU adapter
and metadata formula. Current validation status is kept outside this distribution.

## User controls and RAM contract

Models → local model → Model preset: KV cache precision, context and output
limit. A changed loaded context/thread/cache uses the single explicit
**Save and reload model** action. F16 remains the default; old files are not
migrated. Q8_0/Q4_0 apply only to KV tensors, not model weights, without
calibration or fine-tuning. The adapter forces Flash Attention for quantized
V and rejects incompatible architectures/head dimensions or failed loads.
CPU support is verified on this phone, not promised for other devices.

The estimate includes GGML block scales (34 bytes/32 values for Q8_0,
18/32 for Q4_0), context padding to256 and supported sliding-window layouts.
Input, system instructions, tools, reasoning and final output share context.
The output cap includes reasoning: increasing KV precision savings alone
does not increase that cap or fix an unsuitable model's reasoning behavior.
An explicit Continue response button is offered only on the latest LENGTH
answer; it submits a new normal request with existing permissions and quota.
Opening a chat never submits. Incomplete reasoning and old tools are not replayed.

The RAM table distinguishes file-size estimates from observed model buffers,
KV allocation, a512MiB runtime allowance and currently available Android RAM.
Its ceiling is for a **new load**, without credit for unloading the active
model; insufficient free RAM does not mean the already loaded model cannot
run. Measured model allocations replace smaller file estimates when available.
Engine memory shows model/KV/compute allocations and process PSS separately;
these values must not be added together. No peak-RAM or unload-credit guarantee.
F16 KV is lazy and appears after the first request; quantized KV allocates on load.

Target testing exposed per-byte RandomAccessFile operations in vocabulary
inspection. GgufHeaderInput now reads64KiB blocks while keeping existing
metadata bounds, selected fields and truncation checks. This fixes preview
timeouts without extending production request timeouts. Regression checks
compare exact primitive values, block reads, cross-block seeks and EOF.

## Numerical target evidence

`build/kv-cache/quant-active.json` and `quant-target.json`: same-build F16
control in memory, no historical baseline rewritten. Galaxy A52s SM-A528B,
Android17/API37, arm64 CPU adapter android_armv8.2_2, pinned llama.cpp
8bb3cf0d216a5ae48360179f2931daf284be4d01 / NDK30.0.16248370.
MiniCPM5 Q4_K_M weights in a separate backend, context512, threads1;
the selected production model/presets were preserved. Float32 logits shape[130560]:

| KV | Allocated KV MiB | Logit range | Max abs error vs F16 | Mean abs error | Max/range |
| --- | ---: | --- | ---: | ---: | ---: |
| F16 |21.000|[-12.547943,37.361015]|0|0|0|
| Q8_0 |11.15625|[-13.425138,37.701730]|1.242350|0.170421|0.024892|
| Q4_0 |5.90625|[-9.294688,34.289597]|5.778719|0.597604|0.115785|

Formula and actual allocation match for all formats. Argmax and short greedy
fixture text match on MiniCPM5; on SmolLM2 Q4 greedy text differs. This is not
task-level quality equivalence. No quality dataset was evaluated; Q4 in
particular changes logits substantially. Historical CPU zero-error FAIL remains.

Auxiliary MiniCPM request medians4199/4247/4260ms (F16/Q8/Q4), one warm-up,
five12-token runs including prefill; P90/P99 are the largest of five samples.
Default Android power/clock settings were not controlled; thermal state,
peak RAM, isolated prefill/decode, utilization and power were not sampled.
These are diagnostics, not a complete performance benchmark or speedup claim.
Model buffers2734825472 bytes exceeded file size1561318368 bytes, motivating
the observed-buffer estimate. PSS after these isolated runs includes other
app allocations and is not a KV or peak-memory measurement.

Final release8c17ebcb installed with verified APK hash, host/HTTP/build/lint,
WebView and Firefox LAN PASS.144 matching assets,14 native libraries identical
to those used for numerical probes. Target preview requests57.1/49.0/50.9ms
after buffering (three observations, not latency percentiles). Native preview
uses observed model buffers and matches the active F16 KV88080384 bytes at2048.
Continuation uses an isolated archived LENGTH fixture plus a real subsequent
MiniCPM5 generation, not a claim that the fixture itself was model-generated.
Fresh profile/model/all-preset comparison and exact saved metadata hashes
unchanged; temporary client/data removed, queue idle. No new MotionEvent test.

## Formati di cache KV: fonte unica, compatibilità e raccomandazione

Fonte unica nel codice: `core/.../KvCacheMode.kt` (formati, id `ggml_type`, blocchi),
`KvFormatRules.kt` (vincoli verificati nel sorgente), `KvFormatFilter.kt` (verdetto per modello
e raccomandazione). Il nativo accetta gli stessi id in `native/kv-cache-types.hpp`; l'adattatore
non decide nulla da sé e riceve il `ggml_type` dal core.

### Formati accettati

| Formato | ggml id | Elementi per blocco | Byte per blocco | Nota |
| --- | ---: | ---: | ---: | --- |
| F16 | 1 | 1 | 2 | predefinito, nessuna flash attention forzata |
| Q8_0 | 8 | 32 | 34 | raccomandato dopo F16 |
| Q4_0 | 2 | 32 | 18 | raccomandato quando RAM o contesto lo richiedono |
| Q5_1 | 7 | 32 | 24 | solo verificato nel sorgente |
| Q5_0 | 6 | 32 | 22 | solo verificato nel sorgente |
| Q4_1 | 3 | 32 | 20 | solo verificato nel sorgente |
| IQ4_NL | 20 | 32 | 18 | solo verificato nel sorgente |
| BF16 | 30 | 1 | 2 | non quantizzato, mai raccomandato |
| F32 | 0 | 1 | 4 | non quantizzato, il doppio di F16, mai raccomandato |

I byte per blocco includono gli scale di GGML, come in `KvCacheMode`.

### Vincoli verificati nel sorgente (llama.cpp fissato in `.tools/llama.cpp`)

- `common/arg.cpp` elenca i nove tipi sopra come tipi di cache KV accettati per K e V.
- Il backend CPU (`ggml/src/ggml-cpu/ggml-cpu.c`) ha un `vec_dot` per K e un `to_float` per V
  per tutti i nove tipi; la flash attention CPU (`ggml-cpu/ops.cpp`) li usa così.
- V quantizzato richiede la flash attention (`src/llama-context.cpp`: errore se disabilitata).
  Il nostro adattatore la attiva per ogni formato quantizzato (`native/engine-memory.cpp`);
  F16, F32 e BF16 lasciano il valore predefinito.
- Con flash attention, il numero di elementi della testa K e della testa V di ogni layer deve
  essere multiplo del blocco (`llama-context.cpp`, controlli sui blocchi per K e V).
- Con cache quantizzata e larghezza della testa multipla di 64, llama.cpp applica una rotazione
  Hadamard automatica alle cache K e V (`src/llama-kv-cache.cpp`). Questo cambia i valori
  numerici rispetto a F16; l'effetto sulla qualità non è misurato in questo progetto.
- Grok disabilita la flash attention nel sorgente, ma l'architettura non è tra quelle lette da
  `KvShapeReader`: nessun modello supportato raggiunge quel percorso, quindi non c'è una regola dedicata.
- La cache KV è in RAM. Il runtime pinnato non offre una cache KV su disco in questo build, quindi lo
  spazio di archiviazione del telefono non entra nel filtro.

### Verdetto per modello

Per ogni formato, `KvFormatFilter.evaluate` restituisce:

1. `supported` e `reason`: layout KV sconosciuto (nessun formato verificato); larghezza della testa
   K o V (anche della finestra scorrevole) non multipla del blocco; altrimenti supportato.
2. `kvBytesCurrent` e `kvBytesAutomatic`: byte KV al contesto richiesto e a quello automatico,
   calcolati dalla stima già usata (`ModelMemory`, `AutomaticLimits`, arrotondamento a 256 celle).
3. `fitsRam`: la stima di `ModelMemory` con la RAM disponibile (pesi + KV + margine di runtime di 512 MiB).
   `null` quando il layout non è noto. Il contesto massimo che entra è in `maximumContextTokens`.
4. `fitsTotalRam`: la stessa stima con la RAM totale del telefono, come informazione.
5. `fitsWithLessContext`: il formato non entra al contesto richiesto ma entra con un contesto più piccolo.
6. `recommended`: esattamente un formato, quando ne esiste uno utilizzabile.

Raccomandazione (solo F16, Q8_0, Q4_0, in questo ordine): il primo che entra al contesto richiesto;
se nessuno entra ma qualcuno ha un fit sconosciuto, il primo di questi; altrimenti quello che dà il
contesto massimo più grande sotto la richiesta. F32 e BF16 sono offerti quando sono compatibili
ma non vengono mai raccomandati.

### Caricamento e salvataggio

- Il preset salvato non cambia da solo. Se il formato salvato non è supportato per il modello
  (per esempio dopo la sostituzione del file GGUF), il caricamento usa il formato raccomandato per
  quel caricamento e scrive un avviso nel log (`ModelStorage`). Il valore salvato resta invariato
  finché il master non salva.
- Un salvataggio con formato non supportato viene rifiutato (`400`) con il motivo.
- La pagina del preset mostra solo i formati compatibili come selezionabili. Quelli incompatibili
  sono disabilitati con il motivo. Ogni riga riporta la dimensione KV stimata e un'etichetta di
  adattamento (`Fits`, `Fits up to N tokens`, `Does not fit`, `Fit unknown`), con la raccomandazione.
- Endpoint master: `POST /api/admin/models/{id}/kv-formats` con `{"contextSize": N}`. Non è
  accessibile ai client; le route client restano senza privilegi.

### Stato di verifica

- Host (compilazione e check mirati): `KvFormatChecks` (compatibilità, blocchi,
  RAM, raccomandazione, layout sconosciuto), `KvCacheChecks`, `KvEstimatorChecks`,
  `AutomaticLimitsChecks`, `StreamingLimitsChecks`, `AdminChecks` (con `KvCacheRouteChecks`),
  `tools/model_cache_checks.mjs`, `tools/model_kv_format_checks.mjs`, test nativo
  `native/kv-cache-types-tests.cpp`, controllo di sintassi di `bridge.cpp` e `engine-memory.cpp`.
- Telefono: nessuna verifica in questa fase. Né i formati sorgente-verificati (Q5_1, Q5_0, Q4_1,
  IQ4_NL, BF16, F32) né la lista per modello sono stati caricati o misurati sul dispositivo.
  Restano da fare: caricamento di ogni formato su un modello reale, misura della RAM allocata,
  confronto dei logit con F16 e controllo della UI.
- Qualità e velocità dei formati diversi da F16 non sono misurate: nessuna affermazione di guadagno
  o di equivalenza.

## Streaming: micro-batch automatico (ubatch) per il caricamento a blocchi

Ambito: solo caricamento con streaming a blocchi (`BLOCK_STREAM`) e preset automatico (n_batch = n_ubatch = 512).
Codice: `native/stream-ubatch.hpp` (funzione pura); la decisione è presa una volta al caricamento in
`resolve_streamed_batches` (`native/engine-memory.cpp`), chiamata da `native/bridge.cpp` prima della creazione del
contesto. Test: `native/stream-ubatch-tests.cpp`, eseguito da `tools/streaming-host-tests.sh`. Valori espliciti
non cambiano.

**Perché.** Ogni ubatch fa un passaggio completo sui pesi letti dalla memoria. Con P token di prompt in ubatch
da U token, la lettura dallo storage è circa `ceil(P / U) * S`, con S byte streamati per passaggio. Il ring
(`native/stream-ring.cpp`) tiene tre slot e legge in anticipo il blocco successivo mentre il corrente calcola
(`block_begin` accoda fino a `id + slot_count - 1`): il prefill è quindi limitato dall'I/O, circa
`ceil(P / U) * max(S / banda, calcolo per passaggio)`. Raddoppiare U dimezza i passaggi; il costo è la memoria
di attivazione.

**Formula della memoria di attivazione** (f32, limite superiore per token di un ubatch). La API pubblica non
espone la larghezza della rete feed-forward F, quindi si usa F <= 8E:

    per_token = 4 * (6 * E + 3 * F) + 4 * H * C   con F <= 8 * E
              = 120 * E + 4 * H * C               (senza flash attention)
              = 120 * E                           (con flash attention)

E è la larghezza dell'embedding, H le teste di attenzione, C il contesto. Il termine 4·H·C è la riga KQ, che
si materializza solo senza flash attention. Flash attention è considerata attiva solo per le cache KV quantizzate
(`flash_attention_enabled`, lo stesso criterio di `context_params`); con AUTO di llama non si presume nulla e il
termine resta, quindi la stima è conservativa.

**Scelta.** `U = max(floor(allowance / per_token) arrotondato a multipli di 32, 512)`, poi limitato a
`min(C, 2048)`. Il 512 è il pavimento: già funziona sul telefono, quindi un valore inferiore sarebbe una
regressione. L'allowance è `RUNTIME_MARGIN_BYTES` (512 MiB), il margine che il preset riserva già al calcolo e
che i pesi non usano. Host test: monotona nell'allowance, con pavimento 512 e tetto del contesto, allineata, con
fallback 512 se una dimensione è sconosciuta. Esempi con E=2048, H=16: C=4096 senza flash dà U=1056; C=16384
senza flash dà 512 (la riga KQ supera il margine); C=16384 con flash dà 2048.

**Valori riportati.** `nativeBatchSizes` legge `llama_n_batch` e `llama_n_ubatch` dal contesto creato, o i valori
pianificati se il contesto non esiste ancora (F16 è creato alla prima generazione). `LoadedRuntime` e il riepilogo
usano questi valori; `loadedBatch` resta la richiesta del preset, perché serve a decidere il riuso del contesto.
Il log nativo riporta `streamed batch n_batch=… n_ubatch=… context=… flash=…`.

**Effetto atteso (formula, non misura).** Nel regime limitato dall'I/O il rapporto dei tempi di prefill è
`T(512) / T(U) ≈ ceil(P/512) / ceil(P/U)`. Non è una prova di velocità: va misurato sul telefono con prompt di
lunghezza nota, ripetuti, con la stessa banda di lettura.

**Limiti noti.** La stima RAM in core (`ModelMemory`, KV delle finestre scorrevoli con `n_ubatch = min(n_batch, 512)`)
non conosce ancora il valore scelto: per modelli con finestra scorrevole la stima può essere bassa quando U > 512.
Da misurare sul telefono: latenza di prefill per P = 1K, 4K e 8K con U automatico e con U = 512; RAM di calcolo
reale (`llama_get_memory_breakdown`) contro la stima; se il flash attention è attivo nel caso AUTO.

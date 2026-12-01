# P3 — Varianti CPU di llama.cpp scelte a runtime

La modifica è valutata separatamente dai cambiamenti rolling/nativi,
così benchmark e confronto numerico ne isolano gli effetti. Analisi iniziale del sorgente fissato in `.tools/llama.cpp`; implementazione e misure in fondo.

## Situazione attuale

`build/native/CMakeCache.txt`: `GGML_NATIVE=OFF`, `GGML_CPU_ARM_ARCH` vuoto,
`GGML_BACKEND_DL=OFF`, `GGML_CPU_ALL_VARIANTS=OFF`. Nei comandi di compilazione di
`ggml-cpu` non c'è nessun `-march`/`-mcpu`. llama.cpp è quindi compilato per ARMv8.0 di base,
senza i kernel dotprod/fp16/i8mm, e collegato in modo statico dentro `libnodellm.so`.
Misura indicativa della baseline locale: prefill ≈ 15 token/s, decode ≈ 9 token/s.

## Cosa offre il sorgente fissato

`ggml/src/CMakeLists.txt` crea queste varianti Android con `GGML_CPU_ALL_VARIANTS`:
`android_armv8.0_1`, `android_armv8.2_1` (DOTPROD), `android_armv8.2_2` (+FP16),
`android_armv8.6_1` (+MATMUL_INT8), `android_armv9.0_1` (+SVE2), `android_armv9.2_1` (+SVE/SME) e
`android_armv9.2_2` (+SVE/SVE2/SME).
Vincoli: `GGML_CPU_ALL_VARIANTS` richiede `GGML_BACKEND_DL`, che a sua volta richiede
`BUILD_SHARED_LIBS` (riga 188). È incompatibile con `GGML_CPU_ARM_ARCH`.

Non si sceglie un `-march` fisso: andrebbe in SIGILL sui telefoni senza dotprod e
violerebbe la regola di non dedurre le capacità del dispositivo dai test su un solo telefono.

## Modifiche previste

1. `native/CMakeLists.txt`: `BUILD_SHARED_LIBS=ON` per llama/ggml, `GGML_BACKEND_DL=ON`,
   `GGML_CPU_ALL_VARIANTS=ON`; `libnodellm.so` si collega a `libllama.so`.
2. `tools/build-native.sh`: `ANDROID_STL=c++_shared` (con più librerie condivise
   `c++_static` duplica il runtime C++ in ogni libreria); copia in `build/native-libs/` di
   `libllama.so`, `libggml.so`, `libggml-base.so`, `libggml-cpu-android_*.so`,
   `libc++_shared.so`. Licenze invariate (stesso codice).
3. `bridge.cpp`: prima di `llama_backend_init`, `ggml_backend_load_all_from_path` con il
   `nativeLibraryDir` passato da Kotlin. Se nessuna variante si carica, errore chiaro e
   nessun fallback silenzioso.
4. Capacità: esporre al master la variante caricata (nome del backend CPU), letta dal runtime.

## Verifica richiesta

- Build e lint; elenco e dimensione delle `.so` nell'APK; allineamento 16 KiB di tutte.
- Sul telefono: variante caricata riportata dal runtime e coerente con `HWCAP` di `/proc/cpuinfo`.
- Benchmark `device-smoke.py --benchmark` in ordine AB/BA: warmup, mediana, P90, prefill e
  decode separati, thread, temperatura batteria/zone leggibili.
- Numerica: logits contro la baseline numerica (`files/smoke/sampling-baseline*`, da non
  sovrascrivere). Riportare errore massimo, medio e relativo; i kernel dotprod possono
  cambiare gli ultimi bit, quindi va documentata la tolleranza e l'output greedy
  confrontato. Nessun miglioramento dichiarato senza queste misure.

## Rilettura del sorgente fissato, 14 ottobre 17:43 CEST

Commit nel manifest: `8bb3cf0d216a5ae48360179f2931daf284be4d01`. La lista
Android ha sette varianti (incluse le due SME), non cinque; piano aggiornato.
`ggml-cpu/CMakeLists.txt` separa la funzione di scoring dall'ISA ottimizzata
per impedire l'inlining di istruzioni specifiche in quel controllo. Lo scoring
ARM in `arch/arm/cpu-feats.cpp` rifiuta le feature mancanti prima della scelta.
Il registro carica il punteggio migliore e rifiuta score zero.

La sola stringa nome backend «CPU» non identifica la libreria scelta: la
diagnostica dovrà distinguere feature del backend effettivo, capacità runtime
e variante caricata, usando soltanto interfacce verificate nel sorgente.
Prima di modificare il runtime: conservare APK baseline, parametri e dati
termici; la baseline numerica precedente resta immutabile. Nessuna variante
abilitata o accelerazione dichiarata da questa rilettura.

Compilazione preliminare isolata PASS: `build/p3-preview/configure.log`,
`build.log`, `elf-report.json`. Copia del solo adapter in source/, nessuna
modifica a native/ o all'APK UI. Shared C++, backend DL e tutte le sette
varianti, KleidiAI disabilitato per tenere indipendente questa prima verifica.
11 librerie compilate, segmenti LOAD tutti >=16 KiB. Questa evidenza non
conferma ancora packaging Android, selezione sul telefono, numerica o velocità.

## Implementazione e misure sul telefono (14 ottobre sera)

La patch è stata applicata al repository; le evidenze dettagliate restano locali.
Con `useLegacyPackaging = false` le librerie restano nell'APK e `nativeLibraryDir` è vuota, quindi la
scansione di `ggml_backend_load_all_from_path` non le troverebbe: `CpuBackend.kt` elenca le
`libggml-cpu-*.so` installate (APK, split o estratte), `native/cpu-backend.cpp` le apre per nome, usa
`ggml_backend_score` di ognuna e carica la migliore con `ggml_backend_load`. Nessuna variante → errore esplicito.

- APK B `8b255494…`: 7 varianti + `libggml`, `libggml-base`, `libllama`, `libc++_shared`; tutte con LOAD 0x4000,
  `zipalign -P 16` OK, firma v2 OK; +2,3 MB rispetto ad A.
- SM-A528B: variante **`android_armv8.2_2`** (DOTPROD, FP16_VA, REPACK), punteggi 8.0=1, 8.2_1=3, 8.2_2=7,
  8.6/9.x=0, coerente con `/proc/cpuinfo` (`asimddp`, `asimdhp`, niente i8mm/SVE).
- Numerica contro la baseline immutabile (SmolLM2 Q4_K_M, ctx 128, 1 thread): logits [49152] float32, max abs
  0,805, mean abs 0,133, relativo (max/range) 2,6 %, argmax identico, 12 token greedy identici. Il controllo
  esistente richiede errore 0 e quindi fallisce. Concordato22:33: confronto
  cross-variante con errori riportati e argmax/greedy uguali sul solo fixture;
  nessuna equivalenza generale e nessuna ricattura della baseline. Il controllo
  stretto resta invariato; ulteriori task/seed richiedono verifiche separate.
- Limite su B: 43 token di prompt e 16 token greedy identici alla validazione pubblicata.

Benchmark ABBA sul percorso di produzione (`tools/eval/perf-bench.py`: app master, `/api/jobs`, preset reale a
4 thread, prompt ~590 token, 128 token di output, t = 0, 2 warmup + 5 misure per blocco, partenza con stato termico
≤ 1; A = `f3853391…` statico ARMv8.0, B = varianti). Mediane:

| Modello | Prefill A2 / B1 / B2 / A3 (token/s) | Decode A2 / B1 / B2 / A3 (token/s) |
| --- | --- | --- |
| MiniCPM5 2.6B Q4_K_M | 15,3 / 50,5 / 48,3 / 15,2 → **×3,2** | 8,2 / 9,1 / 9,2 / 7,9 → ×1,13 |
| Limite 1B Q4_K_M | 33,4 / 98,9 / 105,3 / 33,4 → **×3,1** | 15,5 / 17,8 / 17,7 / 15,7 → ×1,14 |

Stato termico durante i blocchi 0–2, batteria 32–33,4 °C. Altre misure A (2/4/6 thread) in `bench-A1.json`: 4 thread
è il migliore, 6 peggiora il decode. Non misurati: memoria di picco, potenza, altri telefoni.

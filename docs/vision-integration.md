# Bonsai vision — contratto di integrazione proposto

Questa è preparazione tecnica, non implementazione o capacità dichiarata del nodo.
Adapter nativo mtmd, trasporto/UI, compilazione e prove richiedono evidenze
separate. La provenienza dei pesi consultati è riportata sotto.

## Dati e condizioni osservati

Header letti dai due GGUF verificati, senza caricare o eseguire il modello:

- Lingua: qwen35,24strati, intervallo full attention4, embedding2048;151tensori
  GGML42/Q2_0 e169F32; Hadamardv2 con tied_output. Filetype generale41.
- Vision: clip/qwen3vl_merger, projection2048, patch16, spatial merge2,
 24strati;98tensori Q8_0 e200F32. Image_size768 è metadato del modello,
  non autorizza a ridimensionare ogni input a768x768 ignorando la procedura mtmd.
- `ModelDescriptor` attuale ignora intervallo full attention e stato SSM.
  L'esempio F16/32768token della formula corrente dà1.5GiB per24strati; il solo
  componente KV dei6strati full attention dà384MiB. Stato ricorrente, encoder,
  compute e picchi rimangono ignoti: nessuno dei due numeri è la RAM necessaria.

Evidenze in `build/bonsai-2-2b/{language-metadata,vision-metadata,memory-layout-review}.json`.
Non presentare un fit positivo basato sulla formula per sola attenzione completa.

## Confini del percorso reale

1. Il master associa esplicitamente modello e projector verificati, con SHA e
   provenienza conservati; nessuna scelta basata solo sul nome del file o su
   embedding compatibili. Preservare modello/preset reali e caricamento testuale.
2. I client trasmettono ID di allegati, mai percorsi locali o URL arbitrari.
   Il gateway risolve proprietà, stato e formato dall'archivio dell'owner.
   L'immagine resta un input tipizzato del turno utente, non testo/OCR fittizio.
3. Prima dell'allocazione del bitmap, verificare dimensioni/pixel e byte secondo
   limiti espliciti. Gestire file troncati, immagini piccole compresse con enorme
   dimensione dichiarata, EXIF e alpha. Un magic header non basta a dichiarare READY.
4. Il bridge deve conservare immagini, ordine dei turni e associazioni durante
   selezione del contesto, orchestrazione e rami. Il conteggio deve usare gli stessi
   chunk/token/posizioni della generazione, inclusi output e istruzioni.
5. Pubblicare images=true solo dopo successo del percorso runtime e del projector
   attivi. Un file GGUF che dichiara vision non basta. Video/audio e tool calling
   sono capacità separate, da non abilitare tramite questo smoke.

## API effettive del checkout da verificare nella build

Consultati in sola lettura `.tools/llama.cpp/tools/mtmd/mtmd.h`,
`mtmd-helper.h` e `CMakeLists.txt`; verificare nuovamente la sorgente effettiva
patchata usata per la compilazione. Non aggiornare silenziosamente il vendor.

- Il contesto si inizializza con `mtmd_init_from_file` e il modello testuale;
  controllare `mtmd_support_vision` e ogni errore prima di aggiornare capacità.
- `mtmd_tokenize` richiede corrispondenza esatta fra marker media e bitmap.
  `mtmd_helper_get_n_tokens` e `mtmd_helper_get_n_pos` sono grandezze distinte
  per M-RoPE. Non usare il numero dei token come unica posizione temporale.
- `mtmd_helper_eval_chunks` esegue encode/decode e non è thread-safe: rimane
  sotto l'unico slot fisico d'inferenza. Errori/cancel non liberano backend mentre
  il callback sta ancora usando modello, projector o contesto.
- `batch_max_tokens` è documentato come limite non rigido: la prima immagine
  può superarlo. Non usarlo come protezione RAM o budget del prompt; verificare
  pixel e token prima dell'encode, e configurare i limiti immagine supportati.
- L'helper di decodifica del checkout usa stb per PNG/JPEG, ma indica FFmpeg
  per WebP con MTMD_VIDEO. L'opzione mtmd parte ON, ma Android ha già
  LLAMA_SUBPROCESS OFF di default e il CMake mtmd forza quindi MTMD_VIDEO OFF.
  Verificare i flag effettivi e mantenerli disabilitati; per WebP evitare
  quell'helper e passare RGB tramite il decoder Android compatibile. Nessun FFmpeg di sistema,
  shell o supporto WebP/video inventato. Capacità e diagnostiche per formato
  devono seguire il decoder effettivamente compilato e verificato.

## Fixture e prove successive

`build/bonsai-2-2b/fixtures/manifest.json` fissa SHA, domande e risultati attesi
prima delle inferenze: due immagini con gli stessi oggetti in ordine scambiato,
conteggio4cerchi/2quadrati, testo noto, JPEG EXIF6, PNG alpha, non-immagine,
PNG troncato e header con3.6miliardi di pixel. Sei input positivi e tre negativi.

Pillow ha verificato decodifica, dimensioni, orientamento e colori campione;
tre screenshot di input sono stati rivisti. Il primo controllo semantico ha
trovato il fixture alpha rettangolare pur etichettato square: corretto prima di
inferenze; `fixture-review-first.json` conserva il FAIL. Questo non è preprocessing
NodeLLM, risultato OCR o prova mtmd. Conservare risposte reali, tempi e condizioni
per ogni successiva esecuzione; confronto senza immagine e con ordine scambiato.

Rimangono da implementare e provare: trasporto tipizzato, budget/cancellazione,
caricamento projector, build Android, inferenza nativa e LAN, preservazione e
cleanup delle sole fixture. Nessuna generazione o tool dopo kill viene ripresa.

## Stato ricorrente: aritmetica sorgenti, non misura (17 ottobre)

`build/bonsai-2-2b/recurrent-layout-arithmetic.json` collega SHA dei sorgenti e
header reali a un esempio nominale: una sequenza, nessuno snapshot di rollback,
24strati senza MTP/PLE aggiuntivi, F16 per i6strati full attention e F32 per lo
stato dei18strati ricorrenti. Nel checkout letto, `n_embd_r()` usa
`(conv_kernel-1)*(inner_size+2*group_count*state_size)` e `n_embd_s()` usa
`state_size*inner_size`. Ogni tensore ricorrente ha
`max(1,n_seq_max)*(1+n_rs_seq)` righe; il percorso hybrid seleziona F32
separatamente dalla precisione KV dell'attenzione.

Con questi soli presupposti: R18432 e S262144 elementi per strato/riga,
20201472byte (19.27MiB) ricorrenti, più402653184byte di KV full attention per
32768token; somma nominale422854656byte (403.27MiB). Non sono RAM necessaria o
allocazioni misurate. Padding, metadati, pesi, encoder, compute e picchi restano
esclusi; configurazione e filtri effettivi vanno verificati sul target. Cambiare
F16/Q8/Q4 per l'attenzione non scala automaticamente anche lo stato F32.
Il fit rimane **UNKNOWN**. Nessun caricamento/inferenza o ricattura baseline.

## Provenienza dei pesi consultati

Modello: Prism ML Ternary-Bonsai-2-2B-gguf, revisione
`683f7be2629342a50987627b40881e54761a2430`, metadati e documenti di licenza
Apache2.0/NOTICE conservati con i checksum nell’archivio interno.
Il testo Q2_0 è546689504byte, SHA-256
`c2893fa6f951daee8b7263d5f49b455e57989ef56417a22125b03566dc560650`;
il projector Q8_0 è364664352byte, SHA-256
`ac9934e8d7966d0d62442c202ec8fdad99a045dea79366c1a4a246a46f5c0533`.
Questa provenienza riguarda i file consultati, non dimostra un’inferenza vision
né autorizza ridistribuzione dei pesi senza conservarne i termini applicabili.

## Percorso di generazione con immagini (P3, solo percorso di prova)

`imageInput` resta false nell'API e nella UI pubbliche; il percorso sotto è raggiungibile
solo da una prova strumentata che costruisce il preparatore con un controllo proprio.

- Il motore possiede un contesto mtmd opzionale (`Engine::vision`), dichiarato dopo il
  contesto llama: viene liberato prima di contesto e modello. Si aggancia con
  `VisionRuntime.attach` (errore restituito, mai lanciato: il modello testuale resta usabile)
  e si perde con il motore. Rifiutato con pesi in streaming, GPU o lane parallele.
- Un turno con immagini usa un solo slot: KV nuovo, niente speculazione, snapshot di prefisso,
  riuso della cache né lane. Il turno testuale resta sul codice di prima.
- Il gateway porta solo ID: `Attachments.expand` risolve le immagini READY del proprietario
  in `ChatMessage.images`; la selezione del contesto conserva l'immagine con il suo turno.
  Il testo del prompt contiene un marcatore privato (U+E010) rimosso da ogni testo quando
  ci sono immagini; il nativo verifica che marcatori e immagini coincidano.
- Il nativo costruisce i chunk con `mtmd_tokenize_from_parts` (testo fidato/non fidato come
  per il percorso testuale), controlla il tetto di token immagine prima di ogni encode e
  valuta un chunk alla volta con `mtmd_helper_eval_chunk_single` sotto il lock del motore.
  Le posizioni seguono n_pos (M-RoPE), anche per i token generati.
- Cancellazione: tra i chunk, durante l'encode tramite la callback del grafo del proiettore
  (fette di 8 nodi) e durante la decodifica tramite l'abort di llama; l'output parziale è scartato.

## Projector nella libreria e capacità pubblica (P4)

- Un file è un projector solo se l'intestazione GGUF dichiara architettura `clip`; il nome del file non conta mai.
  Il record resta nella libreria come ogni altro file (SHA-256, provenienza, eliminazione fisica) e non è caricabile da solo.
- L'associazione modello-projector è un atto esplicito del master (`PUT /api/admin/models/{id}/projector`), salvata in
  `projectors.json` (scrittura atomica) con SHA-256, byte, repository/revisione/percorso e data. Il controllo di compatibilità legge
  gli header: encoder visivo dichiarato e `clip.vision.projection_dim` uguale a `embedding_length` del modello; un rifiuto
  riporta i due valori. Un file modificato dopo l'approvazione non viene agganciato. Rimuovere l'associazione, il projector o il
  modello non tocca gli altri file. Il download del projector dal Hub (`/projector-download`) lo associa al termine, dopo SHA-256 e header.
- Versione descrittori 8: aggiunge `embeddingLength`, `projectionDim`, `projectorType`; i record esistenti sono riletti dall'header
  una volta, mantengono id, SHA e provenienza.
- Stima RAM (non una garanzia): `extra = file projector + 110 MiB + 0,625 MiB x tetto token immagine` (256 per impostazione
  predefinita: 424 MiB + 110 + 160 = 694 MiB). Ricavata da una sola coppia misurata sul telefono (Qwen3-VL-2B Q4_K_M + mmproj Q8_0,
  CPU): +335 MiB residenti all'aggancio, VmHWM 2,16 GiB a 256 token e 2,32 GiB a 512, contro 1,57 GiB del solo testo. Il planner
  carica il projector come pesi residenti; se la coppia non entra, il modello si carica solo testo e il motivo è mostrato.
- Capacità: `imageInput` è true solo con projector agganciato, autotest di codifica riuscito (immagine 64x64 generata in codice, esito
  non giudicato sul testo della risposta), pesi residenti, CPU e nessuna lane parallela. Altrimenti false; il master legge il motivo
  in `imageInputReason` e nella sezione Vision di Models. Nessun pulsante camera o allegato immagine in questa fase.

## Lavoro non ripetuto tra i passi di un turno con immagini (10 dicembre 2026)

Ogni passo di un turno con immagini (risultato di uno strumento, domanda successiva) è una richiesta nuova che rilegge tutta la
conversazione. Prima si azzerava la KV e si rieseguiva ogni volta encoder e decodifica dell'immagine. Ora due riusi, entrambi senza
perdita: l'output greedy deve essere identico al re-prefill completo.

- Misura separata (`encode_ms` = solo encoder, `image_decode_ms` = embedding dell'immagine in KV, `text_ms` = chunk di testo; riga
  `image prefill` del log nativo). Qwen3-VL-2B Q4_K_M + mmproj Q8_0, tetto 256, 234 token, 4 thread: encoder 6,3-7,4 s, decodifica
  immagine 3,1-3,9 s, testo 6,9-8,8 s. L'ipotesi del vecchio rapporto (~6 s di encoder, ~3 s di decodifica) è confermata.
- A. Cache degli embedding (`embedding-cache.hpp`, in `VisionContext`): chiave = ambito (file projector, byte, tetto token) + hash
  SHA-256 dei byte dell'immagine preparata + token e posizioni del chunk; LRU limitata a 32 MiB (una voce 234 x 8192 float = 7,3 MiB,
  voce più grande del limite mai salvata, un encode annullato mai salvato); liberata con il projector (scaricamento, nuovo caricamento,
  detach). La decodifica passa da `mtmd_helper_decode_image_chunk` con le stesse posizioni M-RoPE del percorso normale.
- B. Riuso della KV (`image-prefix.hpp`, `PromptCache::chunk_ends/media`): resta in RAM la KV dell'ultimo turno con immagini dello
  stesso proprietario e il passo successivo ne riusa solo i chunk mtmd interi identici (stessi token di testo, oppure stessa immagine:
  hash, numero di celle, avanzamento n_pos) fino al primo che differisce; l'ultimo chunk del prompt si decodifica sempre. Posizione di
  ripresa = celle meno (celle - n_pos) delle immagini; `seq_rm` taglia al bordo del chunk. Solo attenzione completa (modalità
  partial-kv, senza finestra scorrevole); celle scritte da richieste testuali o da altri proprietari non vengono mai riusate, e le celle di
  un turno con immagini non vengono mai riusate da una richiesta testuale. Ogni altra uscita (annullo, errore, memoria bassa) cancella la KV.
- Riuso parziale del chunk di testo dopo l'immagine (`image-text.cpp`): un primo tentativo riusava un prefisso arbitrario e su 20 passi ne
  ha dato 1 con testo diverso, perché la divisione in batch cambia e con essa gli ultimi bit del calcolo. Ora il chunk di testo si decodifica
  sempre a blocchi di `n_batch` token contati dall'inizio del chunk (stessa funzione `decode_text_blocks` nel percorso completo e in quello
  con riuso, al posto di `mtmd_helper_eval_chunk_single`), e si riusano solo blocchi interi del prefisso comune: il resto riparte dallo
  stesso bordo di blocco di un prefill completo, quindi le chiamate di decode sono le stesse. Si riusano solo le celle scritte dal PROMPT
  precedente (`chunk_ends`), mai quelle della sua risposta (decodificata un token per volta, con altre divisioni); l'ultimo token si decodifica
  sempre. Il prompt cache testuale non risolve il problema: ripartiva da un offset qualunque (`reused`) con batch da `n_batch`, quindi non è
  allineato; per questo qui il bordo è assoluto rispetto al chunk. Il log `image prefill` riporta `shared_text` (prefisso comune prima
  dell'allineamento). Prova sul telefono (task `visionreuse`, ora con il flusso `toolLongChain`, 9 flussi): `identical=true`, hash testuale `2d054305...a329` uguale prima/dopo. Ciclo di
  strumenti con risultato di 1500 token: passo 3 prefill 7,0 s con 1984 di 2312 celle riusate (50,3 s senza riuso; prima del blocco
  allineato la decodifica del testo dopo l'immagine era di circa 29 s), passo 4 3,3 s con 2240 di 2394 celle (52,1 s senza riuso).
  Limite: il template di Qwen3-VL riscrive il turno dell'assistente precedente quando arriva un nuovo messaggio utente
  (il ragionamento viene tolto), quindi dopo un follow-up utente il prefisso comune dopo l'immagine è di pochi token e non si riusa nulla;
  il guadagno è nei cicli di strumenti (stesso ultimo messaggio utente) con chunk dopo l'immagine più lungo di un blocco.

Prova sul telefono (SM-A528B, debug, `am instrument` task `visionreuse`, 8 conversazioni di 2-4 passi: descrizione con strumento,
follow-up, OCR con strumento, conteggio con strumento, risultato lungo di 2230 token oltre un batch, due immagini, cambio immagine e
ritorno, testo poi immagine; 23 passi x 3 configurazioni, greedy, 64 token): tutte le risposte identiche fra re-prefill completo, solo cache embedding e
cache più KV (`identical=true`); hash dei tre prompt testuali invariato (`2d054305...a329`) prima, dopo e senza projector.
Prefill del passo (s, completo / A / A+B): strumento passo 2 17,9 / 13,9 / 2,9, passo 3 20,0 / 15,0 / 4,1; follow-up passo 2 18,8 /
13,1 / 2,1; conteggio con strumento passo 2 19,8 / 13,3 / 2,3; OCR passo 2 15,4 / 11,8 / 2,0; risultato lungo 45,7 / 39,9 / 29,0 (il
testo nuovo domina). Il primo passo con un'immagine mai vista non cambia (encoder inevitabile). Tempo totale del passo 2 di strumento
22,4 / 18,8 / 7,8 s. I tempi oscillano con la temperatura (stesso passo 1 senza riuso: 15,2-19,7 s). VmHWM del processo dopo ciascuna
configurazione in ordine: 2,374 / 2,391 / 2,397 GiB (+18 e +24 MiB, cache embedding e KV mantenuta; il picco non è isolato per configurazione).
Limiti: un solo modello (Qwen3-VL-2B, M-RoPE, solo CPU) e un solo dispositivo; i risultati identici sono prova empirica per quel
modello, non una garanzia numerica per altri; WebP, streaming dei pesi, GPU e lane parallele restano rifiutati.

## Self-test cost and stored verdict (18 December 2026)

Evidence (phone log, Qwen3VL-2B-Instruct-Q4_K_M plus mmproj Q8_0, CPU): the self-test took 8316 ms at every start: image encode 262 ms
and 7388 ms of text prefill for 643 prompt tokens, which were the node's system instructions, not the probe.

- The probe is now bare (`GenerationParameters.bareSystem`, reasoning low, 8 answer tokens, the question "Which colors?"): no system
  message, so the text part is the template overhead plus a handful of tokens (host check: a bare prompt is under 100 characters, the
  full prompt more than 20 times larger; the exact token count is NOT measured on the phone yet).
- A passed test is stored per model (`files/vision-verdicts/<hash>.verdict`, atomic write, `VisionVerdictStore`). The key is the model
  SHA-256, size and mtime; the projector SHA-256, size and mtime; the app version, package update time and CPU variant; and the KV
  format. Any difference, a failure, or a damaged file runs the full test again and a failure deletes the entry. A skipped test is
  shown as `selfTest.cached = true`; vision is still offered only after a stored or fresh pass, and the projector is still attached
  on every load.
- Check on the phone: load the pair twice; the log line must read `self-test passed in 0 ms` the second time and a few hundred ms the first.

## Startup warm-up and prefill throughput

- The prefix warm-up (`PrefixWarmup`) already runs outside the queue, in chunks of 1024 tokens, and stops at the next native graph abort.
  Since 18 December it also yields to any job in the global queue (chat, speech, images, master included: `PrefixWarmupPolicy.interactiveBusy`),
  not only to generations waiting for the model lock. Check: `WarmupYieldChecks`. Not covered: voice capture before the STT job is
  queued (recording runs on the device and enters the queue afterwards); a signal for "microphone open" would need the voice stack.
- Native settings on the phone (code, `native/engine-memory.cpp`, `BatchPlanning`): threads = batch threads (tuned, 4 big cores pinned
  by `ggml_cpu_pin_mask`), n_batch = n_ubatch = 256 resident, flash attention on when the KV format allows it, KV format per preset
  (default F16/F16), use_mmap per load mode. Observed: prefill 1024 tokens at 40.4 t/s while short turns of 155 tokens run at 64-69 t/s.
- Candidates, none changed without a measurement: (1) n_ubatch 512 (more reuse of the weight read per batch, more compute buffer RAM);
  (2) threads_batch above the decode threads (prefill is compute-bound, decode memory-bound; A55 cores hurt, see `docs/decode-speed.md`);
  (3) K8 V8 KV to cut attention bandwidth in the 1024-token chunk (quality gate required); (4) warm-up only after the microphone is idle.
- Measurement plan (phone, plugged, cool, one value per block, n >= 5, median and P90, warm-up 2 runs): lock `build/gpu-bench/phone.lock`,
  `tools/eval/perf-bench.py LABEL` for threads 4/5/6; set the preset batch to 128/256/512 in Models and reload; record `prefill tokens=
  ... rate=` lines (`adb logcat -d -s NodeLLM-llama`), thermal status and battery temperature, and compare greedy output at temperature 0.
  The thread tuner sweeps decode and batch threads only: run it from Administration or `POST /api/admin/model/retune`; it does not sweep
  ubatch or the KV format.

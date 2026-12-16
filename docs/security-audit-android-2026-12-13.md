# Audit di sicurezza Android e fuzzing dei parser — 13 dicembre 2026

Stato: revisione statica del sorgente, check su host e fuzzing deterministico su host.
Nessun telefono (ADB non usato), nessuna build release installata, nessun test di
terze parti. Il documento non ripete il rapporto del 22 novembre
([security-audit-2026-11-22.md](security-audit-2026-11-22.md)): riporta solo lo stato
delle voci ancora rilevanti, verificate di nuovo sul sorgente attuale.

Livelli usati, da leggere separatamente:

- **letto**: esito di lettura del sorgente, senza esecuzione;
- **fuzzato su host**: esecuzione deterministica con seed fissi sul jar host privato;
- **dimostrato su host**: PoC eseguito sul jar host;
- **telefono**: nessuna voce. Ogni voce resta da provare sul dispositivo (sezione 7).

Nessuna voce è stata corretta in questa passata: non sono emerse voci High o Critical
confermate. Le proposte di correzione sono in sezione 5, senza modifiche al sorgente.

## 1. Ambito e metodo

| Area | Contenuto | Livello raggiunto |
| --- | --- | --- |
| A — manifest, componenti, backup | `AndroidManifest.xml`, `res/xml/data_extraction_rules.xml`, provider, servizi | letto |
| A — WebView | master (`LocalWebSurface`, `LocalWebClient`), browser (`BrowserWebView`) | letto |
| A — storage e segreti | `EncryptedSecret`, `SearchSecret`, `McpSecretCodec`, `TlsIdentity`, `KeyStorage`, `KeyRegistry` | letto |
| A — aggiornamento app | `AppUpdateManager` | letto |
| A — backup host | `tools/app-backup.py`, `tools/app_backup_*.py`, `build/backups` | letto e ispezionato con `tar tf` |
| A — build | `android/app/build.gradle.kts`, `.gitignore` | letto |
| B — GGUF | `core/GgufMetadata.kt`, `GgufHeaderInput.kt`, `GgufByteSource.kt` | fuzzato su host |
| B — immagini | `ImageHeader.kt`, `ImageExif.kt` | fuzzato su host; un difetto dimostrato |
| B — documenti | `DocumentText.kt`, `ArchiveGuard.kt` (DOCX, ODT, zip) | fuzzato su host |
| B — native JNI | `diffusion-jni.cpp`, `python-jni.c`, `sandbox-jni-protocol.h`, `slot-jni.cpp`, `streaming-gguf.cpp` | letto |
| B — non coperti | `HistoryJson`/`HistoryImport`, `AttachmentStore` (assemblaggio chunk), PDF (PdfBox), JSON dei file salvati (`library.json`, `servers.json`, chiavi) | non eseguito (sezione 8) |

Jar privato: `build/sec-android/host.jar`, compilato con
`NODELLM_HOST_JAR=build/sec-android/host.jar bash -c 'source tools/compiler-env.sh && compile_workspace'`
(esito 0, log in `build/sec-android/compile.log`). Il fuzzer è in
`/tmp/claude-1000/s/789039825778/scratchpad/fuzz` (`Fuzz.kt`, `Main.kt`), fuori dal repository,
come richiesto per il codice usa e getta.

## 2. Superficie di attacco (inventario)

### 2.1 Manifest e componenti

| Elemento | Valore nel sorgente | Esito |
| --- | --- | --- |
| Componenti exported | solo `MainActivity` (launcher) | ok |
| Intent filter | solo `MAIN`/`LAUNCHER`; nessun deep link, nessun receiver | ok |
| Provider | `SharedFileProvider`, `CaptureFileProvider`: `exported=false`, `grantUriPermissions=true` | ok (vedi 3.3) |
| Servizi | `NodeService` non esportato (FGS `specialUse`); `SandboxService` `isolatedProcess=true`; `BrowserService` in `:browser` non esportato | ok |
| Backup | `allowBackup=false`; `dataExtractionRules` esclude `root` sia da cloud sia da device-transfer | ok |
| Cleartext | `usesCleartextTraffic=false`; nessun `networkSecurityConfig` | ok |
| Permessi | INTERNET, ACCESS_NETWORK_STATE, POST_NOTIFICATIONS, FOREGROUND_SERVICE(_SPECIAL_USE), WAKE_LOCK, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, REQUEST_INSTALL_PACKAGES (aggiornamento), query IMAGE_CAPTURE; nessun CAMERA | da giustificare: REQUEST_INSTALL_PACKAGES, vedi F-02 |
| Debuggable | `release`: `isDebuggable=false`; `debug`: `FLAG_DEBUGGABLE` | ok |

### 2.2 WebView

| Punto | Master (`LocalWebSurface`) | Browser (`BrowserWebView`, `:browser`) |
| --- | --- | --- |
| JavaScript | attivo | attivo |
| Bridge (`addJavascriptInterface`) | nessuno nel sorgente (la ricerca trova solo un commento in `NativeChannel.kt:22` e un test); canale con `WebMessagePort` postato solo all'origine `https://nodellm.local` | nessuno |
| `allowFileAccess` / `allowContentAccess` | `false` / `false` | `false` / `false` |
| `allowUniversalAccessFromFileURLs` | non impostato (default `false`) | non impostato |
| Mixed content | `MIXED_CONTENT_NEVER_ALLOW` | `MIXED_CONTENT_NEVER_ALLOW` |
| Caricamento di rete | `shouldInterceptRequest` serve solo gli asset; ogni altra URL riceve 404 | `blockNetworkLoads=true`; serve solo le risposte intercettate (`BrowserIntercept`) |
| Navigazione | `shouldOverrideUrlLoading`: locali restano; link di primo piano con gesto e schema http(s) senza userinfo vanno all'app di sistema; il resto bloccato | solo `https` consentito; `intent`, `file`, `content` bloccati |
| Popup | `setSupportMultipleWindows(false)` | `onCreateWindow` → `false` |
| Download | nessun listener (default: nessun download) | listener vuoto (nessun download) |
| Dialog JS | `alert`/`confirm` nativi (`PageDialogs`) | cancellati (`result.cancel()`) |
| Prompt, file chooser, geolocalizzazione, permessi | file chooser solo per l'allegato, geo non configurata | tutti negati |
| Errori SSL | nessun override: default = annullamento della pagina | nessun override: default = annullamento |
| Safe Browsing | default del sistema (attivo) | default |
| Debug DevTools | `setWebContentsDebuggingEnabled(FLAG_DEBUGGABLE)` | non impostato (default off) |
| Renderer morto | `onRenderProcessGone` gestito dal proprietario | `onDead()` e `return true` |

Esito in lettura: nessuna delle superfici tipiche (bridge JS, accesso a file, universal
access, mixed content, SSL ignorato) è presente. L'unico rischio residuo è dell'anteprima
HTML generata dal modello, già in S3-F1/S3-F2 del rapporto del 22 novembre. Non verificato
sul telefono: il comportamento del WebView sui redirect e sul selettore file.

### 2.3 Storage, segreti, chiavi

| Dato | Dove | Protezione | Esito |
| --- | --- | --- | --- |
| Token di ricerca Brave, Hugging Face, credenziali MCP | `SharedPreferences` `tool-secrets` | `EncryptedSecret`: AES/GCM/NoPadding, chiave AndroidKeyStore non esportabile, IV generato dal provider a ogni cifratura (`cipher.iv` prima della scrittura), tag a 128 bit | letto; nessun segreto in chiaro nelle preferenze (grep su `putString` non trova segreti). Nessun `setUserAuthenticationRequired`: la chiave non si invalida al blocco schermo; una chiave persa (ripristino, cancellazione) fa fallire `read()` con eccezione, da verificare che il chiamante la gestisca |
| Chiavi API dei client | `files/user-keys.json` (`AtomicFile`, nella cartella privata) | solo digest SHA-256 di un segreto di 256 bit (`SecureRandom`, 32 byte), confronto con `MessageDigest.isEqual` | letto; nessun segreto in chiaro su disco |
| Chiave TLS del nodo | AndroidKeyStore `nodellm-tls-ec-v2`, EC secp256r1, `PURPOSE_SIGN` | non esportabile; il certificato è rigenerato se mancano IP o scade | letto; nessuna chiave privata su file |
| Dati chat, allegati, modelli | `files/workspace`, `files/attachments`, `files/models/library.json` | file privati; nessuna cifratura a riposo | come da scelta di prodotto; coperto dal backup (3.4) |
| Log | `Log.*` con `ConnectionFailure`, `NativeChannel`, `NodeRuntime` | stampano classe di errore o messaggio; alcuni `Log.w` stampano `error.message` | letto; nessun token o chiave trovato nei punti esaminati. `NativeGeneration.kt:58` stampa il messaggio dell'errore nativo: da verificare che non includa il prompt |

Generazione di segreti e casualità: `KeyRegistry.issue` usa `SecureRandom` e 32 byte; il
formato `<uuid>.<base64url 43 caratteri>` ha 80 caratteri, accettati solo tra 70 e 100. Il
confronto avviene dopo la ricerca per id pubblico (UUID), non sul segreto. Entropia: 256 bit.
Il digest SHA-256 senza sale è adeguato per segreti casuali di questa entropia.

### 2.4 Aggiornamento dell'app

`AppUpdateManager` scarica l'APK da host GitHub e confronta il SHA-256 solo se esiste l'asset di checksum (riga 73): vedi F-02.

## 3. Esiti per area

### 3.1 Intent, deep link, clipboard

- Nessun `ClipboardManager` né `setPrimaryClip` nel sorgente Android (grep).
- `PendingIntent` con `FLAG_IMMUTABLE` (`NodeIntents.kt:13`); il servizio di stop usa `PendingIntent.getService` con azione esplicita (`NodeService.kt:19`). Nessun intent esterno letto con `getStringExtra`/`getParcelableExtra`.
- Nessun receiver registrato (solo lettura di `ACTION_BATTERY_CHANGED` sticky, `NodeDiagnostics.kt:36`).

### 3.2 Build e firma

- Il build `release` usa il keystore di release solo se `KEYSTORE_FILE` o `KEYSTORE_BASE64` e le tre variabili `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` sono presenti (`build.gradle.kts:16-18`, `:59`); altrimenti l'APK release non è firmato (serve `-Pnodellm.allowUnsignedRelease=true`). Il keystore di debug non è più usato per la release: questo chiude la parte "release firmata con chiave di debug" di S5-F4 (lettura, non verificato con un APK).
- La password `"android"` del keystore di debug è nel sorgente (`build.gradle.kts:42`). Il keystore di debug è in `.tools/` (ignorato da git) e generato sulla macchina: rischio basso, F-07.
- `isMinifyEnabled=false` in release (R8 spento, documentato in `docs/build-ci.md`). Nessun segreto di firma in file versionati: i valori arrivano da variabili d'ambiente.

### 3.3 Provider

- `SharedFileProvider` (`SharedFileProvider.kt:18-24`): segmenti validati come UUID e nome, canonicalizzazione, `target.isFile`, scadenza. Un nome `..` viene rifiutato perché `target` risolve alla radice. Esito: ok.
- `CaptureFileProvider` / `CaptureFolder.resolve` (`CaptureFolder.kt:21-26`): nome vincolato da regex UUID + `.jpg`, canonicalizzazione del genitore, scadenza. Esito: ok.

### 3.4 Backup host (`tools/app-backup.py`)

Il tar copia intere le cartelle `files`, `shared_prefs` e `databases` del pacchetto
(`app_backup_lib.py:8`), escludendo solo pesi (`.gguf`, `.part`, `.partial`) e cache di
prompt (`files/prompt-cache/*.nlpc|*.signature`). Quindi:

- `files/user-keys.json` (digest, non segreti in chiaro) entra nel tar se presente;
- `files/tool-secrets` e la chiave AndroidKeyStore: il ciphertext entra nel tar, ma la chiave
  non esce dal dispositivo: il backup non permette di decifrare i token;
- chat, allegati, workspace e `library.json` entrano in chiaro.

Ispezione dell'ultimo backup (`build/backups/20261213T…`, `app-data.tar`, 4,6 MB): 0 membri
con nomi `key`, `token`, `secret`, `keystore`, `credential`; contiene `files/models/library.json`,
`files/models/download.json`, 22 allegati, 7 file di workspace e tre file in `shared_prefs`.
Il tar non contiene `user-keys.json` in quella cattura (il telefono era senza chiavi emesse in
quel momento, da verificare).

Storage: `build/backups` occupa circa 4,4 GB (`build/` è ignorato da `.gitignore` riga 5;
`manifest.json` e tar hanno modo 0600). `build/assistant-keys` (1,4 MB) contiene artefatti del
precedente lavoro sulle chiavi: non ispezionato in questa passata. `build/` non è in git,
quindi nessun rischio di pubblicazione; il rischio è locale e riguarda dati personali.

### 3.5 GGUF, immagini, documenti

Esiti in sezione 4. `GgufMetadata` limita ogni allocazione (`guard` su `min(file, 64 MiB)`,
`MAX_RETAINED_ARRAY=4096`, tensor count ≤ 100 000, metadata ≤ 4096) e non trattiene la tabella
dei tensori. Il codice nativo è in sezione 4.3.

## 4. Fuzzing e parser

### 4.1 Metodo

- Mutatori deterministici (`java.util.Random` con seed): bit flip; troncamento; sovrascrittura di
  campi di 8 e 4 byte con valori estremi (0, -1, MIN, MAX, 2^31, 2^32, 2^40, 4096/4097, 65536/65537,
  100 000, 2 000 001, 2^20, 255/256, 0x7fffffff, 0x80000000, 0xffffffff); byte di riempimento
  (0x00, 0xFF, 0xC0, 0x80, 0xED, 0xA0, 0xF4, 0x90: UTF-8 invalido e surrogati); NUL; inserimento e
  cancellazione di blocchi; run di 0xFF. Da 1 a 4 mutazioni per caso; 1 caso su 10 è il fixture intatto.
- Fixture validi: GGUF v3 sintetico (metadati stringa, u32, array di bool, array di stringhe per
  il vocabolario, array di u32, due tensori); PNG 16×12; JPEG 16×12 con APP1 EXIF (orientamento);
  WebP VP8X; DOCX e ODT minimi in zip.
- Oracolo: ogni chiamata gira su un thread con timeout di 5 s; eccezioni ammesse
  `IllegalArgumentException` (incluso `DocumentRejected`), `IllegalStateException`, `java.io.IOException`
  (incluso `ZipException`, `EOFException`, `CharacterCodingException`). Qualsiasi altra eccezione,
  `Error` (OOM, StackOverflow), timeout o allocazione per chiamata oltre 64 MiB è un fallimento.
  Allocazione misurata con `ThreadMXBean.getThreadAllocatedBytes`.
- Minimizzazione per firma di fallimento (non necessaria: nessun fallimento). Heap JVM `-Xmx512m`.

### 4.2 Risultati

Esecuzione finale: 25 000 iterazioni per target con seed 789 e seed 4242 (350 000 totali), più
una passata di 2 000 con seed 789 come prova preliminare.

| Target | Iterazioni (x2 seed) | ok | rifiutati (eccezione attesa) | inattese | timeout | oltre 64 MiB | max allocato per chiamata |
| --- | --- | --- | --- | --- | --- | --- | --- |
| GGUF (`GgufMetadata.read`) | 50 000 | 55 | 49 945 | 0 | 0 | 0 | 186 KiB |
| PNG (`ImageHeader.size/complete`) | 50 000 | 50 000 | 0 | 0 | 0 | 0 | 1 KiB |
| JPEG + EXIF (`ImageHeader`, `ImageExif.orientation`) | 50 000 | 50 000 | 0 | 0 | 0 | 0 | 66 KiB |
| WebP (`ImageHeader`) | 50 000 | 50 000 | 0 | 0 | 0 | 0 | 1 KiB |
| DOCX (`DocumentText.extract`) | 50 000 | 8 141 | 41 859 | 0 | 0 | 0 | 974 KiB |
| ODT (`DocumentText.extract`) | 50 000 | 11 734 | 38 266 | 0 | 0 | 0 | 956 KiB |
| zip (`ArchiveGuard.check`) | 50 000 | 20 194 | 29 806 | 0 | 0 | 0 | 898 KiB |

Totale: 350 000 iterazioni, 0 eccezioni inattese, 0 timeout, 0 superamenti del limite di
allocazione. Nota di copertura:

- `ImageHeader` e `ImageExif` restituiscono `null`/1 su ogni errore (`runCatching`): il fuzzer
  verifica solo l'assenza di eccezioni, timeout e allocazioni. Il difetto F-01 non è stato
  trovato dal fuzzer ma con una verifica semantica (sezione 4.4).
- GGUF: quasi tutti i casi sono rifiutati dal guard di lunghezza. La copertura di metadati validi
  e profondi è bassa (sezione 8: generatore consapevole della struttura, da aggiungere).

### 4.3 Lettura del codice nativo (non eseguita)

| ID | File:riga | Osservazione | Gravità |
| --- | --- | --- | --- |
| N-1 | `native/diffusion-jni.cpp:142` | `NewByteArray((jsize)bytes)` con `bytes` `size_t` da `sd_tensor_byte_size`: troncamento se supera 2^31-1; `out` nullo con eccezione pendente. Irraggiungibile: `ImageGeneration.kt:18` limita a 64..1024 px multipli di 64, quindi al massimo 1024×1024×3 = 3 MiB | Info (difesa in profondità) |
| N-2 | `native/sandbox-jni-protocol.h:27` | somma `headerLength + (jsize)outLength + 1 + (jsize)errLength` senza controllo; la lunghezza è limitata dal chiamante ("must already be cut"), non verificato per ogni percorso | Info |
| N-3 | `native/python-jni.c:8-20` | `malloc(size)` con `size` da `GetArrayLength` già limitato a 32 KiB; `output[16384]` e `written` da runtime; `NewByteArray(header+written)` limitato | Info |
| N-4 | `native/streaming-gguf.cpp:23` | `dataOffset + gguf_get_tensor_offset(...)` in `uint64_t` senza controllo di overflow. Il loader di llama.cpp verifica i limiti dei tensori (`ggml/src/gguf.cpp:378`, `absolute_offset > end_offset`) prima di restituire l'header, quindi è protetto solo dal parser vendorizzato: vedi sezione 6 | Low (condizionato) |
| N-5 | `native/slot-jni.cpp:32` | `NewByteArray(static_cast<jsize>(size))` su chunk di generazione; dimensione piccola per costruzione; in caso di OOM ritorna `false` con eccezione pendente | Info |
| N-6 | `native/diffusion-jni.cpp:12` | `GetStringUTFChars` con controllo di nullo e rilascio: corretto | ok |

`streaming-gguf.cpp` usa solo l'API di llama.cpp (conteggi e offset); `ranges.reserve(count)`
(riga 20) dipende da `gguf.cpp:526`.

### 4.4 Difetto confermato: `ImageHeader.complete` (F-01)

Dimostrazione: file WebP VP8X di 30 byte con campo RIFF = `0x80000000`
(`/tmp/claude-1000/s/789039825778/scratchpad/fuzz/poc/Poc.kt`):

```
size=Size(width=16, height=12) complete=true
(atteso complete=false: il file è di 30 byte, RIFF dichiara circa 2 GiB)
contrasto RIFF=22: complete=true (atteso true)
```

Causa: `head.le32(4)` restituisce `Int` con segno (`ImageHeader.kt:74`), quindi un valore ≥ 2^31
diventa negativo e `negativo + 8L <= length` è vero. Il ramo colpito è `else` (riga 38), usato
per i WebP. Effetto: la porta di completezza di `AndroidImageDecoder.kt:24` accetta un WebP
troncato; il decoder fallisce più avanti. Gravità: **Low**.

## 5. Elenco rilievi

Stati: **patch proposta** = nessuna modifica al sorgente, correzione descritta; **aperto** =
da verificare; **info** = nessun intervento.

| ID | Gravità | File:riga | Titolo | PoC o input fuzz | Stato |
| --- | --- | --- | --- | --- | --- |
| F-01 | Low | `gateway/src/main/kotlin/nodellm/gateway/ImageHeader.kt:38` | `complete()` accetta WebP troncato se RIFF ≥ 2 GiB | `poc/Poc.kt` (WebP 30 byte, RIFF=0x80000000) | **corretto** (host, sezione 10) |
| F-02 | Medium | `android/app/src/main/java/nodellm/android/AppUpdateManager.kt:73-76` | Installazione di un APK senza verifica SHA-256 quando la release non ha l'asset di checksum | lettura; checksum e APK dalla stessa origine | **corretto** (logica host; Android non eseguito, sezione 10) |
| F-03 | Low | `android/app/build.gradle.kts:42` | password del keystore di debug nel sorgente | lettura | info (solo debug, keystore non versionato) |
| F-04 | Low | `native/streaming-gguf.cpp:23` | somma `uint64` senza controllo di overflow | lettura | **corretto nel sorgente** (`checked-add.hpp`, sezione 10); pin llama.cpp ancora da verificare (sezione 6) |
| F-05 | Info | `native/diffusion-jni.cpp:142` | troncamento `(jsize)bytes` | lettura; irraggiungibile per i limiti di `ImageGeneration.kt:18` | info |
| F-06 | Info | `native/sandbox-jni-protocol.h:27`, `native/python-jni.c:20` | cast `jsize` su lunghezze del runtime | lettura; limiti a monte | info |
| F-07 | Low | `tools/app-backup.py` + `tools/app_backup_lib.py:8` | il backup host copia `files/` intero, con dati personali in chiaro; `build/backups` ~4,4 GB | ispezione del tar | info (non in git; rischio locale) |
| F-08 | Low | `android/app/src/main/java/nodellm/android/EncryptedSecret.kt:19-22` | chiave AndroidKeyStore senza binding di autenticazione; perdita della chiave fa fallire `read()` | lettura | aperto (verificare il chiamante) |
| F-09 | Info | `android/app/build.gradle.kts:16-18,59` | la release non è più firmata con il keystore di debug (chiude la parte release di S5-F4) | lettura | ok (non verificato con APK) |
| F-10 | Info | `LocalWebSurface.kt`, `LocalWebClient.kt`, `BrowserWebView.kt` | nessun bridge JS, nessun accesso a file, mixed content off, SSL annullato di default | lettura, `WebViewSmoke.kt:53,79-80` | ok (non verificato sul telefono) |
| F-11 | Info | `CaptureFolder.kt:21-26`, `SharedFileProvider.kt:18-24` | provider con validazione di nome e canonicalizzazione | lettura | ok |
| F-12 | Info | `core/KeyRegistry.kt:18,67,85-95` | segreti a 256 bit, digest SHA-256, confronto costante | lettura | ok |

Voci del rapporto del 22 novembre riconfermate sul sorgente (solo quelle toccate):
S1-F3 (debuggable e DevTools): riconfermata come lettura. S5-F4 (release con chiave di debug):
parte release chiusa in build; la password di debug resta. S2-F1/S2-F9 e le altre voci HTTP non sono
state riesaminate in questa passata.

## 6. Librerie vendorizzate: versioni e avvisi

Versioni pinnate in `tools/ci/pins.env`. Il checkout su disco `.tools/llama.cpp` non è verificato
come quel commit: il `HEAD` git locale riporta `e32a9749…`, quindi il confronto va fatto con il
zip verificato (SHA-256 nei pin) o con `git merge-base --is-ancestor` sul repository upstream.

| Componente | Versione pinnata | Avvisi noti con classe rilevante | Esposizione |
| --- | --- | --- | --- |
| llama.cpp | `8bb3cf0d216a5ae48360179f2931daf284be4d01` | CVE-2025-53630: overflow intero in `gguf_init_from_file_impl` (`ggml/src/gguf.cpp`) con overflow heap, corretto nel commit `26a48ad6…` (release b5854) — [NVD](https://nvd.nist.gov/vuln/detail/CVE-2025-53630), [GHSA-vgg9-87g3-85w8 via Red Hat](https://bugzilla.redhat.com/show_bug.cgi?id=2379370); GHSA-3p4r-fq3f-q74v stesso punto, via `llama-quantize`/`llama-imatrix` con `no_alloc=false` — [GitHub advisory](https://github.com/ggml-org/llama.cpp/security/advisories/GHSA-3p4r-fq3f-q74v); CVE-2026-27940: overflow intero prima di b8146, possibile duplicato — [NVD](https://nvd.nist.gov/vuln/detail/CVE-2026-27940) | **Da verificare.** Il pin è successivo o precedente a b8146? Se precedente, il loader GGUF nel processo principale è esposto (sezione 5 del rapporto del 22 novembre, S5-F2). Non dichiarare esposizione senza il controllo del commit; la via è raggiungibile dal caricamento di un GGUF non fidato dal master |
| stable-diffusion.cpp | `da52b0f2ccd6310d0466acc3add1402bdde4d3ed` (ggml `5db9ef67…`) | CVE-2026-47747, -47749, -47750: overflow heap nel parser `.ckpt` (pickle), corretti in `master-584-0a7ae07` — [Rapid7 47750](https://www.rapid7.com/db/vulnerabilities/cve-2026-47750/), [Rapid7 47749](https://www.rapid7.com/db/vulnerabilities/cve-2026-47749/), [Tenable 47747](https://www.tenable.com/cve/CVE-2026-47747). CVE-2026-70659: overflow heap con file imatrix duplicato — [Red Hat](https://access.redhat.com/security/cve/CVE-2026-70659). Nessun avviso sul parser GGUF | **Da verificare.** Il jar usa solo modelli da Hugging Face in formato GGUF (`.ckpt` e imatrix non sono caricabili dall'app, da confermare nel loader): classe non raggiungibile se il percorso non è presente |
| MicroPython | `v1.29.0` (`0fd6c573…`) | CVE-2026-1998: corruzione di memoria in `mp_import_all` (`py/runtime.c`), riportato per versioni fino a 1.27.0 — [Feedly](https://feedly.com/cve/vendors/micropython); CVE-2024-8946, -8947, -8948, CVE-2023-7158: versioni precedenti — [NVD 8946](https://nvd.nist.gov/vuln/detail/CVE-2024-8946) | Nessun avviso trovato per 1.29.0: non dichiarare assenza di vulnerabilità. Il runtime Python/MicroPython è nel sandbox isolato (`isolatedProcess`) |
| QuickJS | `2026-06-04` | non ricercato in questa passata | da fare |
| Gson, NanoHTTPD, PdfBox | pin in `tools/ci/pins.env` e in `docs/dependencies.md` | non ricercati in questa passata | da fare |

Ricerche fatte con WebSearch, senza aprire le pagine una per una: gli identificativi vanno riletti sulle fonti.

## 7. Verifiche da fare sul telefono o sulla build reale

Nessuna eseguita. Richiedono il telefono e le guardie di the coordination note (backup fresco).

1. Build release installata: nessun socket DevTools.
   `adb shell cat /proc/net/unix | grep webview_devtools` deve essere vuoto (S1-F3).
2. Firma release: `apksigner verify --print-certs <apk release>`; il certificato deve essere quello del keystore di release, non quello di debug (F-09).
3. Aggiornamento: con una release senza asset di checksum, verificare il rifiuto o l'accettazione (F-02) con un APK di prova in un account di test.
4. Decodifica WebP troncato con RIFF gonfio: caricare il file in allegato e verificare il messaggio (F-01).
5. Chiave AndroidKeyStore persa: cancellare i dati dell'app di prova e riavviare; la schermata dei token non deve bloccarsi (F-08).
6. Log: `adb logcat -d | grep NodeLLM` durante una generazione con un prompt contenente un marcatore; il marcatore non deve comparire nei `Log.w` di `NativeGeneration` (sezione 2.3).
7. Parser XML su Android: un DOCX reale e uno con DOCTYPE, verificando la regola di S4-F5 (già in lista del 22 novembre).

## 8. Non eseguito e prossimi passi

- Parser JSON dei file salvati (`library.json`, `servers.json`, chiavi, `HistoryJson`): nessun fuzzing; il tipo è `internal` e richiede un oggetto di prova o riflessione.
- `HistoryImport` e `AttachmentStore` (assemblaggio dei chunk, limiti di offset): nessun fuzzing.
- PDF (PdfBox): nessun fuzzing, nessun tetto di tempo (S5-F6 del rapporto precedente).
- GGUF: generatore consapevole della struttura (tensori validi, array annidati non ammessi, offset di dati validi), per superare il rifiuto precoce.
- Native C++: nessun fuzzing; servirebbe una build NDK host-side dei soli file di parsing, con ASan/UBSan.
- Ripetizione del fuzzing: `bash -c 'source tools/compiler-env.sh && java -Xmx512m -cp "<scratchpad>/fuzz/out:build/sec-android/host.jar:$stdlib:$gson" MainKt 25000 789 <dir>'`

## 9. Proposte di correzione (F-01, F-02 e F-04 applicate: stato in sezione 10)

F-01 (`ImageHeader.kt:38`): usare il valore senza segno.

```kotlin
else -> Integer.toUnsignedLong(head.le32(4)) + 8L <= length
```

Regressione proposta (`gateway/src/test/kotlin/nodellm/gateway/ImageChecks.kt`): WebP di 30
byte con RIFF `0x80000000` → `complete` deve essere `false`; con RIFF `22` → `true`.

F-02 (`AppUpdateManager.kt:69-75`): rifiutare l'installazione se manca il checksum, oppure
confrontare il certificato firmante dell'APK con quello dell'app installata prima di `launchInstall`.
Il sistema impone già la stessa firma: la correzione è difesa in profondità.

F-04 (`native/streaming-gguf.cpp:23`): verificare `offset <= UINT64_MAX - dataOffset` prima di sommare.

## 10. Status

Aggiornamento sulle voci F-01, F-02 e F-04, dopo la correzione sul sorgente. Build e check su host;
nessuna prova sul telefono.

- **F-01 (corretto, host)**: `ImageHeader.complete` legge la dimensione RIFF senza segno. Regressione in
  `ImageChecks.kt` (WebP di 30 byte con RIFF `0x80000000`): fallisce prima della correzione, passa dopo.
- **F-02 (corretto, host per la logica; Android non eseguito)**: `AppUpdatePolicy.checksumUrl` rifiuta la
  release senza asset `.sha256` prima di scaricare l'APK (`AppUpdateChecks.kt`); `AppUpdateManager.download`
  verifica sempre il SHA-256. Limite: checksum e APK provengono dalla stessa origine GitHub, quindi il
  controllo rileva solo corruzione o troncamento, non un APK sostituito sull'origine. Non è una verifica
  di autenticità: quella richiede una firma o un certificato fuori banda.
- **F-04 (corretto, host parziale)**: `native/checked-add.hpp` è usato per l'offset dei tensori in
  `streaming-gguf.cpp`; `native/checked-add-tests.cpp` copre il limite e il caso di wrap. Il percorso GGUF
  non ha un test di overflow: il file di test esistente (`native-gguf-test.sh`) passa, ma non costruisce
  un header con offset che avvolge.
- **Versioni llama.cpp (sezione 6), correzione**: `.tools/llama.cpp` è una copia senza `.git`. Il
  riferimento a `e32a9749` nel paragrafo precedente è l'HEAD del repository NodeLLM, non di llama.cpp. Non
  è stato possibile verificare con `git merge-base` se i commit di correzione di CVE-2025-53630 (b5854) e
  CVE-2026-27940 (b8146) sono nel pin `8bb3cf0`: serve la storia upstream. Il pin non è stato modificato.


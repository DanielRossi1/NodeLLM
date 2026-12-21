# Build da sorgente e CI (GitHub Actions)

Questo documento descrive come l'APK di NodeLLM viene compilato da un clone pulito, quali segreti
servono per la firma e come installare la release. Stato delle verifiche: vedi la sezione
«Verifiche eseguite» in fondo.

## Cosa fa la pipeline

Il workflow è `.github/workflows/android.yml` ed è eseguito su `ubuntu-latest`:

1. **Strumenti del runner**: Temurin JDK 21, Node 22, Android SDK con piattaforma 35,
   build-tools 35.0.0 e NDK `30.0.16248370`, Gradle 8.9.
2. **Sorgenti esterne** con `tools/ci/bootstrap.sh`, alle versioni fissate in `tools/ci/pins.env`:
   - llama.cpp al commit `8bb3cf0d216a5ae48360179f2931daf284be4d01`, archivio GitHub verificato con SHA-256;
   - whisper.cpp v1.9.6 (motore speech-to-text, MIT), commit `96ec4d9823e9d0211944172da35f9f29134af990`, archivio GitHub verificato con SHA-256 (`WHISPER_ZIP_SHA256`); ggml incluso nel sorgente, compilato in `libnodellm-stt` con `tools/build-stt.sh`;
   - QuickJS 2026-06-04, archivio ufficiale verificato con SHA-256;
   - MicroPython v1.29.0, commit `0fd6c573ea815774668bbb16b8e197c8822368b2` verificato dopo il fetch;
   - Lua e SQLite non vengono scaricati: sono in `native/third_party`.
   Lo script scrive anche `.tools/manifest.json`, letto dai controlli sul pin di llama.cpp.
3. **Build**: `tools/build-android.sh release`. Lo script compila le librerie native con CMake
   fuori da Gradle (come in locale), poi Gradle. Con questo argomento lo script esegue anche `assembleDebug`
   (comportamento predefinito invariato) e **non** i controlli della modalità release. La modalità release
   si richiede con `tools/build-android.sh release`, usato dal workflow. Su push non-tag e pull request la build è
   non firmata (`-Pnodellm.allowUnsignedRelease=true`); su tag `v*` la versione viene dal tag e la firma usa i segreti.
4. **Controlli host**: `tools/check.sh`, dopo lo step `jinja2` (versione `JINJA2_VERSION` in `tools/ci/pins.env`,
   installata con `pip --user` dopo `setup-python` 3.12: il Python di sistema di Ubuntu è gestito da PEP 668 e
   rifiuta l'installazione utente).
5. **Firma**: `tools/ci/sign-apk.sh` firma di nuovo l'APK release con la stessa chiave dei segreti, se presenti.
   Verifica la firma e l'allineamento a 16 KB.
6. **Artefatto**: `nodellm-<versionName>.apk` e il file `.sha256`, caricati come artefatto del workflow (30 giorni).
7. **Release**: se il riferimento è un tag `v*`, lo stesso APK e lo SHA-256 vengono pubblicati in una GitHub Release.

Le variabili di ambiente che collegano il runner agli script sono documentate in ciascun file.

**Ordine di ricerca degli strumenti (nessun percorso fisso della macchina).** Ogni script cerca nell'ordine:
variabile esplicita (`NODELLM_*`), poi posizione standard del runner o dell'SDK (`ANDROID_HOME`,
`ANDROID_SDK_ROOT`, `JAVA_HOME`, `PATH`, `GECKOWEBDRIVER`), infine la cartella `.tools/` del repository,
usata in locale. Il codice che risolve questi percorsi è in `tools/host_toolchain.py` (NDK, JDK, geckodriver,
Firefox) e `tools/kotlin_classpath.py` (compilatore Kotlin).

- **NDK**: `NODELLM_NDK_HOME`, poi `<sdk>/ndk/<NDK_VERSION>`; la versione è `NDK_VERSION` in `tools/ci/pins.env`.
- **Kotlin**: solo la versione dichiarata in `android/build.gradle.kts` (2.0.21); cercata nella cache Gradle
  (`GRADLE_CACHE_ROOT`, `MAVEN_CACHE_ROOT`, `.gradle-home/`) e in `.tools/gradle/lib`. Un jar 1.9.x non viene scelto.
- **geckodriver e Firefox** per `tools/html_preview_browser_checks.py`: `.tools/geckodriver/geckodriver`, poi
  `$GECKOWEBDRIVER/geckodriver`, poi `PATH`. Se mancano, lo script termina con un messaggio che li nomina.
- **JDK** per `javap` e `java`: `NODELLM_JAVA_HOME`, `JAVA_HOME`, `.tools/jdk`, `PATH`.
Gli script di build accettano override opzionali, con il comportamento locale invariato:
`NODELLM_JAVA_HOME`, `NODELLM_ANDROID_SDK`, `NODELLM_NDK_HOME`, `NODELLM_GRADLE`,
`NODELLM_LLAMA_SOURCE`, `NODELLM_MICROPYTHON_SOURCE`.

## Segreti da configurare

Impostare in **Settings → Secrets and variables → Actions** del repository (non nel codice):

| Segreto | Contenuto |
| --- | --- |
| `KEYSTORE_BASE64` | keystore PKCS#12 di release codificato in base64 su una riga |
| `KEYSTORE_PASSWORD` | password del keystore |
| `KEY_ALIAS` | alias della chiave di firma |
| `KEY_PASSWORD` | password della chiave |

Creazione del keystore, da fare una sola volta e da conservare fuori dal repository:

```bash
keytool -genkeypair -keystore nodellm-release.p12 -storetype PKCS12 \
  -alias nodellm -keyalg RSA -keysize 4096 -validity 10000
base64 -w0 nodellm-release.p12 > nodellm-release.p12.b64   # copiare il contenuto nel segreto KEYSTORE_BASE64
```

Gli stessi quattro segreti sono passati anche allo step di build: Gradle firma l'APK release con
`KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` e `KEY_PASSWORD` (nomi delle variabili d'ambiente).

Il keystore deve restare lo stesso per tutte le release: un cambio di chiave impedisce l'aggiornamento
delle installazioni esistenti. Non committare `*.p12`, `*.jks` o `*.keystore` (il `.gitignore` li esclude).

**Senza segreti** la build release fallisce subito, con un messaggio che nomina le variabili mancanti:
nessun APK release viene prodotto firmato con una chiave temporanea. L'unico APK non firmato è quello
di prova locale descritto sotto, che richiede un'opzione esplicita.

## Build release locale

Con il keystore a disposizione (fuori dal repository, mai in `.tools/`):

```bash
export KEYSTORE_FILE=/percorso/assoluto/nodellm-release.p12   # oppure KEYSTORE_BASE64="$(base64 -w0 nodellm-release.p12)"
export KEYSTORE_PASSWORD='...' KEY_ALIAS=nodellm KEY_PASSWORD='...'
bash tools/build-android.sh release
```

`KEYSTORE_FILE` è letto da Gradle; un percorso relativo è riferito a `android/app`, quindi conviene usare
un percorso assoluto. `KEYSTORE_BASE64` è decodificato in `build/release-signing/release.p12` (cartella di build,
ignorata da git): cancellarla al termine se la macchina non è personale.

La modalità `release` esegue `assembleRelease`, poi verifica l'APK risultante:

- firma v2 con `apksigner verify` (solo APK firmati) e allineamento a 16 KB con `zipalign -P 16`;
- nessuna sezione `.debug_*` nelle librerie native dell'APK (`llvm-readelf`);
- controllo dei simboli JNI (`tools/jni_symbol_check.py`) sulle librerie estratte dall'APK e sulle classi release;
- stampa di byte e SHA-256 dell'APK e dimensione di ogni libreria nativa.

Output: `android/app/build/outputs/apk/release/app-release.apk`.

**Solo prova locale di dimensioni, senza firma:**

```bash
bash tools/build-android.sh release -Pnodellm.allowUnsignedRelease=true
```

Produce `app-release-unsigned.apk`, che non è installabile né distribuibile. Vale solo per i controlli
di dimensione e simboli.

**Versione.** `versionCode` predefinito 1, `versionName` predefinito `1.4.0`. Si sovrascrivono con
`-Pnodellm.versionCode=N -Pnodellm.versionName=X`. Il valore `versionName = "1.4.0"` in
`android/app/build.gradle.kts` è letto dallo step di firma del workflow: va mantenuto come riga letterale.

Un APK release firmato con la chiave di release non si installa sopra una build debug (firme diverse):
serve disinstallare, con perdita dei dati locali.

## Ottimizzazione dell'APK

- **Librerie native strippate solo in release.** AGP rimuove i simboli soltanto se trova lo strip dell'NDK.
  `android/app/build.gradle.kts` fissa `ndkVersion` alla versione in `.tools/manifest.json`, la stessa che
  compila le librerie. La build debug conserva i simboli (`keepDebugSymbols`) per la diagnostica.
- **`storage-bench`** (`libstorage-bench.so`, bench di banda con `run-as`) è escluso dall'APK release. Resta nel debug.
- **R8 / minify: non attivo.** Non è stato verificato sul telefono e può rimuovere classi usate via JNI,
  reflection o JSON. Nessuna regola ProGuard è definita (`proguard-rules.pro` non esiste). Da affrontare
  come fase separata, con prova sul telefono.
- **Permessi di manifest.** `ACCESS_NETWORK_STATE` è usato da `NetworkStatus.online`, che legge
  `activeNetwork` e `getNetworkCapabilities` per attendere la rete nei retry dei download: va mantenuto.
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` serve solo a `AndroidNodeControl.requestBackgroundExemption`,
  raggiunto dalla sola azione esplicita del master (`POST /api/admin/node/background`), che apre la finestra
  di sistema. La lettura dello stato (`isIgnoringBatteryOptimizations`) non dipende dal permesso.

## Installazione della release

### Dalla pagina Releases

1. Aprire la release `v*` su GitHub.
2. Scaricare `nodellm-<versione>.apk` e `nodellm-<versione>.apk.sha256`.
3. Verificare l'impronta sul computer: `sha256sum -c nodellm-<versione>.apk.sha256`.
4. Sul telefono, consentire l'installazione da questa fonte e aprire il file APK.

### Con Obtainium

Aggiungere l'app con l'URL del repository GitHub. Obtainium cerca gli APK nelle release.
Il pacchetto deve essere firmato con la stessa chiave delle versioni precedenti, altrimenti Obtainium
non può aggiornarlo. Per questo le release vanno firmate con i segreti descritti sopra.

## Verifiche eseguite

Stato al 30 novembre 2026. Ogni voce indica dove è stata eseguita la prova.

| Verifica | Esito | Dove |
| --- | --- | --- |
| `bootstrap.sh` su directory scratch (`NODELLM_TOOLS_DIR`), con download reali | PASS: llama.cpp (SHA-256 uguale al pin), QuickJS (SHA-256), MicroPython (commit); seconda esecuzione senza download | host, directory scratch rimossa dopo la prova |
| Le quattro patch llama.cpp si applicano in sequenza al sorgente scaricato | PASS (applicate in ordine su copia scratch) | host |
| `bash -n` su tutti gli script toccati o nuovi | PASS | host |
| YAML del workflow | PASS (parsing con PyYAML) | host |
| `sign-apk.sh` senza segreti e con un keystore PKCS#12 di prova, secrets mancanti | PASS, con alias di prova e verifica dell'allineamento | host, keystore di prova rimosso dopo la prova |
| `prepublish-scan.sh` | eseguito in locale; il rapporto generato non è distribuito | host |
| Scansione pre-pubblicazione con allowlist (`tools/ci/prepublish-allow.json`, voce per percorso esatto e regola, con motivo) | PASS: 0 finding non ammessi, 0 voci obsolete, 174 finding ammessi; test `prepublish_allow_checks.py`; inserita in `check.sh` (circa 2 s), non ancora eseguita dal check completo | host |
| `check.sh` completo del 18/12/2026 (dopo STT/TTS, MCP diretto, adapter di confine) | PASS: CHECK_EXIT=0 in circa 433 s; Kotlin 525/0; web, licenze, boundary (42 import ammessi, 0 nuovi), prepublish 2828 file 0 non ammessi 219 in allowlist 0 obsoleti, path leak APK 0; log `build/check-full-20261218b.log` (non distribuito) | host |
| `check.sh` completo del 18/12/2026 dopo le modifiche run j (sweep memoria thread, TTS: SpeechChunks, BufferedPlayer, TtsQuality, TtsBench, TtsCpuSets, cpu_mask nativo) | PASS: EXIT=0 (CHECK_EXIT=0) dopo una correzione di confine: `TtsBench.kt` non importa più `java.io.File`, la lettura di `/proc/self/status` è nell'adapter debug `TtsBenchReceiver.kt` e il parser `TtsBench.parseVmRssKb` è coperto da `PeakSamplerChecks.kt`; boundary 42 import ammessi in 35 file, 0 nuovi; prepublish 2834 file, 0 non ammessi, 219 in allowlist, 0 obsoleti; log `build/check-20261218-post-j2.log` (primo tentativo fallito su boundary, log `build/check-20261218-post-j.log`) | host |
| `check.sh` completo del 2026-12-18 (verifica di stato pulito, senza modifiche) | PASS: EXIT=0 (CHECK_EXIT=0) senza correzioni; l'unica riga "accuracy 0.456 below 0.99" è l'autocontrollo negativo voluto (tool_choice_selfcheck PASS, 441 controlli); build APK debug via `tools/build-android.sh` BUILD_EXIT=0, APK `android/app/build/outputs/apk/debug/app-debug.apk` sha256 `1d1aae63d389018cc8611a42a447351114b0e6b2f4ac11395a633145add23d1c`; asset web (job-session, chat-recovery, handsfree, dictation-transport, node-voice) uguali ai sorgenti per SHA-256; log `build/check-20261218-clean.log`, `build/gradle-20261218r.log` (non distribuiti) | host, nessun test sul telefono |
| `shellcheck` | non disponibile nell'ambiente: non eseguito | - |
| Workflow su GitHub Actions | NON eseguito: nessun push, nessuna chiamata al servizio | - |
| `check.sh` e build release del workflow sul runner | NON verificati (solo host locale: `check.sh` CHECK_EXIT=0, release non firmata BUILD_EXIT=0) | - |
| Build release firmata con keystore usa-e-getta (`KEYSTORE_BASE64` e variabili CI), in `build/release-test/` | PASS: `apksigner` v2, `zipalign -P 16`, nessun `.debug_*`, JNI release PASS; APK circa 25 MB | host, keystore non committato |
| Build release senza segreti | PASS: fallisce con messaggio che nomina le variabili | host |
| Build release non firmata con `-Pnodellm.allowUnsignedRelease=true` e `-Pnodellm.versionName` | PASS: `app-release-unsigned.apk`, versione applicata | host |
| `assembleDebugAndroidTest lintDebug` | PASS: firma debug invariata (stesso certificato), debug con simboli (circa 133 MB), lint 0 errori, 14 avvisi | host |
| `tools/android_debug_surface_checks.py` | PASS: la release usa la firma `release` dall'ambiente o resta non firmata; debug invariato | host |
| Workflow: YAML e segreti nello step di build | PASS (parsing YAML); nomi uguali a quelli di `sign-apk.sh` | host |
| Scansione pre-pubblicazione (`tools/ci/prepublish_scan.py`) del 16/12, con regole PAT GitHub fine-grained, Slack, JWT e Bearer | PASS: 2552 file, 0 non ammessi, 135 in allowlist, 0 obsoleti; test con regole nuove; audit della storia Git: 360 occorrenze, tutte valutate innocue | host |
| `tools/apk_path_leak_check.py` (in `check.sh`) dopo il remap dei percorsi | PASS: 0 occorrenze di percorsi della macchina di build nell'APK `6dc04710…` (457.571.071 byte); nei `.so` di debug le occorrenze sono passate da 24.179 a 0 con `-ffile-prefix-map` e `-fdebug-prefix-map` | host |
| Installazione e prova sul telefono | NON eseguite (la release firmata non si installa sopra il debug) | - |
| Installazione e prova sul telefono | NON eseguite | - |
| 2026-12-21: `tools/check.sh` completo (log `build/check-20261221-clean.log`, EXIT=0; unica correzione: due commenti in `JobEngine.kt` e `MasterPreemptionChecks.kt` riformulati per la scansione pre-pubblicazione) | PASS; build Android `bash tools/build-android.sh` (log `build/gradle-20261221a.log`, `:app:compileDebugKotlin` eseguito, non UP-TO-DATE, BUILD SUCCESSFUL). APK debug `android/app/build/outputs/apk/debug/app-debug.apk`, sha256 `7dc14cda1f8b81630ab87684b80924f2424014480daf86f23621a3cfec2adac0`; i 5 asset web (`job-session`, `history-drawer`, `tool-controls`, `models-page`, `chat-recovery`) corrispondono ai sorgenti in `web/` | host; telefono non toccato |

Confine dei moduli (`tools/boundary_checks.py`, test `tools/boundary_checks_selfcheck.py`, eseguiti da `check.sh`):
`core` e `gateway` non importano `android.*`, `nodellm.android`, `nodellm.host` (nessuna eccezione), e `core` non
importa `nodellm.gateway`. Gli import di piattaforma e di I/O (`java.io.File`, `java.net.*`, `java.nio.file.*`)
sono un debito soggetto a cricchetto (ratchet): ogni file è elencato in `tools/boundary-allowlist.json` con gli import esatti ammessi.
Un import nuovo o non elencato fallisce; una voce il cui import non esiste più fallisce come obsoleta. La lista si
modifica solo per rimuovere voci quando un porting è completato, con `python3 -I -B tools/boundary_checks.py --update`
(il comando rifiuta import vietati e nuove voci, e lascia invariata la lista in caso di rifiuto).
Stato del cricchetto (16/12, host): 50/42 → 48/40 → 47/40 → 42/35, cioè 42 import di piattaforma ammessi in 35 file dall'ultimo run diretto di `boundary_checks.py`. Il porting esagonale ha porte per storage, MCP e ricerca web con adattatori e fake; i passi restanti sono nel piano di lavoro.
Compilazione host (`tools/compiler-env.sh`, `compile_workspace`): per scoperta di directory, senza elenco per file. Entrano `core/src`, `gateway/src` e `host/src`, più i sorgenti del pacchetto `nodellm.android` che non importano API di piattaforma (`tools/host_android_sources.py`, chiusura sui riferimenti dello stesso pacchetto).

Limiti noti della pipeline:

- Il workflow non è mai stato eseguito su GitHub Actions: la prova reale del runner è ancora da fare.
- Le azioni sono fissate per SHA di commit (il commento accanto indica la versione maggiore). Il titolare deve
  verificare che i SHA corrispondano alle versioni indicate prima della distribuzione.
- La versione NDK è installata con `sdkmanager`: la disponibilità di `ndk;30.0.16248370` sul repository
  Android non è stata verificata da questo ambiente.
- Il download di llama.cpp usa l'archivio generato da GitHub per il commit. Se GitHub rigenerasse l'archivio,
  la verifica SHA-256 fallirebbe in modo esplicito: il pin va aggiornato deliberatamente.
- Il controllo di dimensione dei sorgenti (`tools/source_limits.py`) passa nel candidato 1.0.
- APK debug: l'APK del 14–15 dicembre conteneva 22.230.343 byte di padding a zero tra le voci zip (479.777.957 byte in totale);
  l'APK del 16 dicembre ne ha circa 0,86 MB (458,5 MB), senza voci rimosse. Lo strumento che ha scritto il padding non è stato
  individuato: confrontare l'archivio prodotto dal build con l'APK prima della prossima release.
- Remap dei percorsi (16/12): la build release non è stata ricostruita dopo il remap, quindi la presenza di percorsi
  della macchina di build nei simboli di una release non è verificata. Eseguire `tools/apk_path_leak_check.py` sulla prossima release.
- Questa pipeline non rende il build riproducibile per F-Droid: restano aperti licenza, sorgenti vendorizzati
  e ricetta del buildserver F-Droid.

# Audit di sicurezza — 22 novembre 2026

Stato: revisione statica avversaria con correzioni verificate su host. Nessuna
prova di questi interventi sul telefono: al momento della stesura nessun dispositivo
era collegato. Le voci sono quindi in uno di questi livelli, da leggere sempre
separatamente:

- **compilato**: il codice compila (workspace Kotlin, `g++ -fsyntax-only`);
- **verificato su host**: check JVM, Node o C++ eseguiti sul sorgente attuale;
- **verificato sul telefono**: nessuna voce di questo documento.

Aggiornamento della sera: lo smoke androidTest su SM-A528B (device test 5) ha verificato sul telefono HTTPS, sandbox, management,
WebView, inferenza e API a contesto 2048. Le singole voci sopra restano invariate finché non sono collegate esplicitamente a quelle prove.

Quali voci sono state verificate sul telefono: le prove sul dispositivo del 22 novembre 2026
(device tests 1…5) riportano HTTPS, sandbox, management, WebView, inferenza e API a contesto
2048 come verificati sul dispositivo, mentre gli attacchi avversariali e le ricariche non misurate restano
aperti. Gli interventi di correzione (attesa del master per il modello, ripresa del risveglio, ripristino della
scelta del modello, chiusura del motore conversazioni, rilettura del registro modelli, errore del ring dello
streaming, recupero del renderer WebView) sono solo host e compilazione, senza prove sul telefono.

Il rapporto grezzo di ogni area resta negli appunti interni di revisione e non è
distribuito con il repository. Questo documento riporta esiti, prove e rischi.

## 1. Ambito e metodo

Revisione del confine di fiducia del nodo, con scenari di attaccante:

| Area | Contenuto |
| --- | --- |
| S1 — autorizzazione e identità | chiavi, ruoli, isolamento per `userId`, cancellazione dei dati, debuggabilità |
| S2 — HTTP, parser, coda, DoS | parser JSON, slot `/v1`, ReDoS, connessioni LAN prima dell'autenticazione, allegati |
| S3 — interfaccia web e WebView | sink HTML, anteprima in sandbox, canale master, esportazioni |
| S4 — strumenti, LLM, prompt injection | policy degli strumenti, provenienza degli URL, skill, archivi, delimitatori |
| S5 — nativo, Android, GGUF, segreti | tokenizzazione, parser GGUF, template Jinja, firma, storage, TLS |
| Bug hunt | file cambiati dall'ultima build installata sul telefono (web admin, server Android, JNI, memoria) |

Gli scenari sono stati ricostruiti dal sorgente e verificati con check mirati. Le
ipotesi sul comportamento di Android, della WebView e del modello non sono state
eseguite: sono indicate come verifiche da fare sul telefono (sezione 6).

## 2. Sintesi

- Il confine HTTP/master tiene: le chiavi sono casuali a 256 bit e confrontate a tempo
  costante; ogni rotta controlla lo scope; `/api/admin*` e lo stato sono raggiungibili
  solo dal canale nativo; il modello non può alzare priorità o budget.
- Le due criticità della prima revisione (JSON annidato che termina il processo, slot
  `/v1` mai rilasciato) sono corrette sul host con prove di regressione.
- Restano aperti soprattutto rilievi di medio e basso livello: anteprima HTML, esportazioni,
  bind su tutte le interfacce, PdfBox, credenziali MCP e Brave condivise.
- Il rischio più rilevante accettato è il parsing del GGUF nel processo principale
  (sezione 5).

## 3. Tabella dei rilievi

Stati: **corretto host** = correzione nel sorgente e check host eseguito con esito;
**aperto** = nessuna correzione; **rischio accettato** = non corretto, residuo
documentato in sezione 5.

### 3.1 Autorizzazione e identità (S1)

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| S1-F1 | Media | `userId` non univoco fra chiavi | corretto host | `userId` UUID per le nuove chiavi; nome occupato → 409 `CLIENT_NAME_TAKEN` (`KeyIdentityChecks`, `ClientIdentityChecks`) |
| S1-F2 | Media | "Dimentica" non cancellava i dati utente | corretto host | `purgeData` solo per chiavi revocate o scadute (409 `KEY_ACTIVE`), blocco dell'utente, 409 `USER_BUSY` senza cancellazioni parziali (`UserPurgeChecks`, `ClientIdentityChecks`) |
| S1-F3 | Media | WebView debuggabile e nessun build di release | corretto host | DevTools solo se `FLAG_DEBUGGABLE`; buildType `release` con `isDebuggable=false` (`tools/android_debug_surface_checks.py`). Socket DevTools da controllare sul telefono; firma: vedi S5-F4 |
| S1-F4 | Bassa | `GET /api/jobs` esponeva campi interni | corretto host | Solo `id`, `endpoint`, `state`, `submittedAt` (`ClientExposureChecks`) |
| S1-F5 | Bassa | `mcp.tools` è ALLOW di default | aperto | Espone nomi e schemi dei server MCP abilitati; nessun segreto. Decisione: ASK o elenco pubblicato |
| S1-F6 | Bassa | Skill del master visibili a ogni utente | aperto | Le skill private per identità sono corrette (S4-F3); le condivise restano visibili: decisione di prodotto |
| S1-F7 | Bassa | Ricevute di ammissione condivise | corretto host | Tetto per `userId` client 256 → 64; il master non è soggetto al tetto per owner (`ClientExposureChecks`, `MasterReceiptCapChecks`). Residuo: più chiavi emesse allo stesso utente possono saturare il pool client |
| S1-F8 | Bassa | Chiave di "ricorda questo dispositivo" in `localStorage` | rischio accettato | Contratto di [browser-access](browser-access.md); nessun sink HTML dinamico (regressione da mantenere) |

### 3.2 HTTP, parser, coda e DoS (S2)

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| S2-F1 | Critica | JSON annidato: `StackOverflowError` che termina il processo | corretto host | Profondità massima 64 prima del parse (`JsonDepth`); parser HTTP stretto (`StrictJson`); `AndroidServer` risponde 500 generico e il worker sopravvive (`StrictJsonChecks`, `HttpHardeningChecks`, `ConnectionGuardChecks`). Comportamento del thread su Android: da verificare |
| S2-F2 | Critica | Slot `/v1` mai rilasciato dopo lo stream | corretto host | Slot liberato alla fine della generazione; stream senza lettore per 30 s chiuso e job annullato (`CompletionStreamChecks`, `CompletionSlotChecks`, `StreamWatchChecks`) |
| S2-F3 | Alta | Socket lenti prima dell'autenticazione bloccano il listener | corretto host | Deadline di lettura di 10 s armata al primo byte; massimo 6 socket per indirizzo; 2 worker riservati; massimo 16 richieste per connessione keep-alive (`HttpHardeningChecks`, `ConnectionGuardChecks`, `StreamBudgetChecks`). Residuo: un NAT con più di sei client condivide il tetto |
| S2-F4 | Alta | ReDoS quadratico in `WebText` (`web.fetch`) | corretto host | Scanner lineare `HtmlScan`; ricerca web su `HtmlElements` (`MarkupLinearChecks`, `WebSearchScanChecks`). Cambio voluto: un `>` tra virgolette chiude il tag, quindi quel markup non è più un risultato |
| S2-F5 | Alta (condizionata) | ReDoS esponenziale nel parser Qwen | corretto host | Blocco senza backtracking ambiguo, al massimo 4 chiamate per turno (`QwenParserLinearChecks`). Il ReDoS non è stato riprodotto sul JDK host: la correzione è difensiva. Cambio voluto: un valore con `</parameter>` letterale è rifiutato |
| S2-F6 | Alta (condizionata) | OOM con completamenti concorrenti di allegati | corretto host | Sniffing a blocchi da 8 KiB; completamento sotto gate di 2 permessi con attesa massima di 5 s (`AttachmentStreamChecks`). Heap reale non misurato |
| S2-F7 | Media | Nessun limite di frequenza; job di stream abbandonati | corretto host | 60 richieste al minuto per chiave, 600 per i poll di stato (`RateLimitPollChecks`, `HttpHardeningChecks`); stream abbandonati annullati (`CompletionStreamChecks`) |
| S2-F8 | Bassa | Riserva delle ricevute | corretto host | Vedi S1-F7 (`MasterReceiptCapChecks`) |
| S2-F9 | Bassa | Messaggi interni trapelati al client | corretto host (parziale) | Risposta 500 generica (`ConnectionGuardChecks`). Residuo: il prefisso `SERVER INTERNAL ERROR: IOException` di NanoHTTPD (sezione 5) |
| S2-F10 | Bassa | Quote e rete | aperto | Corretto: scadenza di 1 h per upload incompleti (`HttpHardeningChecks.uploadExpiryChecks`). Aperto: bind su `0.0.0.0`; quota allegati solo per utente; suite TLS del provider non fissate; 503 spurio quando `tools` non è un array |

### 3.3 Interfaccia web e WebView (S3)

| ID | Gravità | Titolo | Stato | Nota |
| --- | --- | --- | --- | --- |
| S3-F1 | Media | Anteprima HTML: navigazione del frame e dichiarazione UI non veritiera | aperto | Il frame `allow-scripts` può navigare e il testo UI dice il contrario. Sul telefono le richieste non locali sono intercettate con 404: da verificare. Fix previsto: non eseguire script del modello |
| S3-F2 | Media | Anteprima HTML: `input type=file` nel frame | aperto | Il selettore può essere aperto da uno script del modello. Stesso fix di S3-F1 |
| S3-F3 | Media (condizionata) | WebView master debuggabile | corretto host (parziale) | Vedi S1-F3; il socket DevTools deve risultare assente nella build di release |
| S3-F4 | Bassa | Esportazione di HTML generato con script | aperto | `page.html` salvato eseguibile da altre app; `image/svg+xml` nell'allowlist senza uso |
| S3-F5 | Bassa | Testo del link diverso dall'host | aperto | Testo scelto dal modello; nessun avviso dell'host reale |
| S3-F6 | Bassa | Chiave client in `localStorage` | rischio accettato | Come S1-F8 |

### 3.4 Strumenti, LLM e prompt injection (S4)

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| S4-F1 | Alta | Token speciali del template nel contenuto non fidato | corretto host | Segmenti: `parse_special` solo sui marker del template; contenuto non fidato senza token speciali; sentinelle (`prompt-segments-tests`, `prompt-spans-tests`, `check-templates` con 78 confronti esatti, `PromptSpanChecks`). Residuo: fallback che altera il testo (sezione 5). Stesso difetto di S5-F1 |
| S4-F2 | Alta (con `auto_read`) | `web.fetch` senza approvazione verso URL costruiti dal modello | corretto host (parziale) | Un fetch parte senza approvazione solo per URL digitati dall'utente o presenti in un risultato di ricerca, lunghi al più 512 caratteri (`FetchProvenanceChecks`, `ConversationFetchProvenanceChecks`). Dopo la passata successiva gli URL presenti nel testo di allegati e documenti non sono più trattati come digitati; userinfo rifiutato (G3). `web.search`: rischio accettato (sezione 5) |
| S4-F3 | Media | `skills.create` globale, sovrascritture | corretto host | Skill con proprietario; i client creano solo skill private, max 8 per utente (`SkillOwnerChecks`, `SkillRegistryChecks`, `SkillRemovalOwnerChecks`, `SkillBudgetChecks`). Residuo: budget di byte condiviso |
| S4-F4 | Media | Bomba di decompressione ZIP (`mimetype`) | corretto host | `ArchiveGuard`: 2000 parti, 64 MiB dichiarati, rapporto 100:1, conteggio dei byte reali (`DocumentArchiveChecks`). PdfBox: vedi S5-F6 |
| S4-F5 | Bassa | DOCTYPE in UTF-16 aggira il controllo | corretto host | `SafeXml` con DOCTYPE rifiutato indipendentemente dalla codifica (`DocumentArchiveChecks`). Supporto delle feature SAX su Android: da verificare |
| S4-F6 | Media | Delimitatori `<<<`/`>>>` degli allegati rompibili | corretto host | `UntrustedBlock` con token casuale di 16 byte per blocco (`UntrustedBlockChecks`) |
| S4-F7 | Media | `AGENTS.md` del progetto trattato come istruzione | corretto host (parziale) | Cornice con autorità inferiore alla policy del nodo, contenuto delimitato (`ProjectMemoryChecks`, `ProjectWriteChecks`). Residuo: l'approvazione di `project.write_file` non è cambiata |
| S4-F8 | Bassa | Bearer MCP inviato anche su `http://` | corretto host | Bearer solo su `https` o loopback (`McpBearerChecks`, `McpHandshakeChecks`) |
| S4-F9 | Media (progetto) | Credenziali MCP e chiave Brave condivise fra identità | aperto | Nessun isolamento per identità; da decidere con il modello dei permessi |

### 3.5 Nativo, Android, GGUF e segreti (S5)

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| S5-F1 | Media | `parse_special` sul prompt intero | corretto host | Stesso difetto di S4-F1 |
| S5-F2 | Alta (condizionata) | GGUF analizzato da llama.cpp nel processo principale | rischio accettato | Sezione 5 |
| S5-F3 | Media | Template Jinja senza budget | corretto host (parziale) | Patch di budget: 500 000 passi, 3 s, 64 MiB di output, 4 MiB per valore, 100 000 elementi in `range()` (casi `execution budget`, `too many items`, `too much output` in `check-templates`). Residuo: sezione 5 |
| S5-F4 | Media | APK di debug firmato con chiave nota | rischio accettato | Il buildType `release` non è debuggabile (S1-F3) ma è firmato con il keystore di debug del repository; la password è nel sorgente. Sezione 5 |
| S5-F5 | Bassa | Listener su tutte le interfacce, slot senza limite per IP | aperto | Admission e deadline sono corrette (S2-F3); il bind resta su `0.0.0.0` |
| S5-F6 | Bassa | PdfBox senza budget di tempo | aperto | Limite di pagine dopo il caricamento; nessun tetto di caratteri durante l'estrazione; nessun timeout |
| S5-F7 | Bassa | Verifica DNS senza pinning | aperto | Rischio basso: host fissi (`huggingface.co`, `hf.co`, `api.search.brave.com`) |
| S5-F8 | Bassa | Nome file del journal di download non validato | aperto | Rilevante solo con journal manomesso nella cartella privata |
| S5-F9 | Bassa | Controllo di isolamento della sandbox auto-dichiarato | rischio accettato | La garanzia è `isolatedProcess`; il flag è informativo |
| S5-F10 | Bassa | NaN e `null` nel nativo | aperto | Validazione dopo il prefill, non prima; `bytes()` senza controllo di `null` |
| S5-F11 | Bassa | Funzioni di probe nella libreria di produzione | aperto | Non raggiungibili via HTTP; da separare nelle build di test |
| S5-F12 | Alta (regressione) | ABI di `nativeLoad` e `swa_full` perso in un commento | corretto host | Firma JNI allineata con il chiamante; `params.swa_full = false` ripristinato (`g++ -fsyntax-only`). Il confronto P17 sul telefono non è ancora ripetuto |

### 3.6 Bug hunt su file cambiati

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| BH-W1 | Media | Salvataggio preset azzera thread automatici e batch | corretto host | `PresetDefaultsChecks`, `tools/model_preset_refresh_checks.mjs` |
| BH-W2 | Media | Il 409 di nome occupato non indica l'utente | corretto host | `ClientIdentityChecks`, `tools/admin_identity_checks.mjs` |
| BH-W3 | Media | `Throwable` nasconde OOM e `StackOverflowError` | corretto host | `ConnectionGuardChecks`: 500 per `StackOverflowError`, OOM chiude senza 500, worker sopravvive |
| BH-W4 | Media | `RESERVED_WORKERS` non applicato | corretto host | `ConnectionGuardChecks.reservedWorkerChecks`. Effetto voluto: il nono socket da un nuovo indirizzo viene chiuso subito |
| BH-W5 | Bassa | Deadline attiva durante l'attesa keep-alive | corretto host | `ConnectionGuardChecks.idleKeepAliveChecks` |
| BH-W6 | Bassa | Purge di una chiave attiva | corretto host | `UserPurgeChecks`: solo chiavi revocate o scadute |
| BH-W7 | Bassa | Baseline del preset stantia | corretto host | `tools/model_cache_checks.mjs`: baseline aggiornata dopo il salvataggio |
| BH-W8 | Bassa | Verdetto RAM ricalcolato nel client | corretto host | `tools/model_memory_checks.mjs`: il verdetto del server ha la precedenza |
| BH-W9 | Bassa | `streaming` malformato produce 500 | corretto host (solo codice) | Validazione booleana nella rotta `memory` di `ModelAdminRoutes`; manca un test di rotta |
| BH-W10 | Bassa | Fallback `skill.owner \|\| ''` nella cancellazione | aperto | `web/node-skills-ui.js` conserva il fallback; la cancellazione per proprietario è in place |
| BH-W11 | Bassa | Selettore file della WebView senza risposta | aperto | `LocalWebSurface.kt`: comportamento di Android non verificato |
| BH-W12 | Info | Release firmata con chiave di debug | rischio accettato | Vedi S5-F4 |
| BH-N1 | Alta | Stima RAM di un ricaricamento con il motore ancora vivo | corretto host | `ModelSwap`: plan → release → load, con rollback (`ModelSwapChecks`, `AutomaticLimitsChecks`). Test JNI non eseguito |
| BH-N2 | Media | `n_batch` 512 in streaming e buffer di calcolo | aperto | Da misurare sul telefono con streaming on/off |
| BH-N3 | Bassa | 65 messaggi più la risposta alla domanda | corretto host | Limite nativo 66 con `static_assert`; `NativePromptChecks`. Nessun test runtime |
| BH-N4 | Bassa | Chiusura del ragionamento saltata | corretto host | `native/reasoning-budget-tests.cpp` con `-Werror` |
| BH-N5 | Bassa | `GetStringUTFChars` può restituire `NULL` | corretto host (compilato) | Controllo e `DeleteLocalRef`; `g++ -fsyntax-only -Werror` |
| BH-N6 | Bassa | Contesto minimo sotto 128 o non entrante | corretto host | `Limits.fits` e rifiuto prima del rilascio (`AutomaticLimitsChecks`, `ModelStorageChecks`) |

Conteggio delle 63 voci: **corrette sul host 40** (di cui 5 solo parzialmente, 2 solo
compilate o solo a livello di codice); **aperte 17**; **rischio accettato 6** (S1-F8,
S3-F6, S5-F2, S5-F4, S5-F9, BH-W12). Nessuna voce è marcata come verificata sul telefono.

## 4. Modifiche di comportamento e limiti delle correzioni

- Le chiavi generate, il formato delle API e i permessi del master non sono cambiati.
- Le modifiche di comportamento visibili sono dichiarate nelle note delle singole voci
  (S2-F4, S2-F5, S2-F7, BH-W4, S4-F2). Le API pubbliche sono descritte in [api.md](api.md).

## 5. Rischi residui espliciti

1. **GGUF analizzato nel processo principale senza isolamento** (S5-F2). Solo il master
   può caricare modelli. Il download da Hugging Face è verificato con SHA-256 del
   repository, che è esso stesso una fonte esterna. Il controllo Kotlin copre solo
   l'intestazione (`GgufMetadata`); la tabella dei tensori non è validata e il
   loader non è fuzzato. Un bug nel loader di llama.cpp può dare esecuzione di codice
   con l'UID dell'app, dove risiedono token decifrati e registro delle chiavi.
2. **`web.search` senza approvazione in `auto_read`** (S4-F2). La query, costruita dal
   modello, viene inviata al provider senza richiesta esplicita. È accettato, con
   il rischio di trasferire parti della conversazione.
3. **Alterazione del testo nel fallback** (S4-F1, S5-F1). Per i template che dipendono
   dal contenuto del messaggio, il testo viene modificato con un carattere invisibile
   (esempio: `</think>` in una risposta storica). La risposta del modello cambia
   leggermente; il contenuto non fidato non ottiene token speciali.
4. **Ambito del budget Jinja** (S5-F3). Il budget copre i passi, il tempo e l'output
   dei percorsi conteggiati; i builtin che allocano internamente sono limitati solo
   dalla dimensione degli input.
5. **Marcatori di un solo carattere** (S4-F1). I marker di un carattere non possono
   essere tagliati: sono trattati come testo normale e non sono neutralizzati.
6. **Release firmata con la chiave di debug** (S5-F4, BH-W12). La password del keystore
   è nel sorgente. Un APK con la stessa firma può aggiornare l'app installata. Serve
   una chiave dedicata fuori dal repository prima di qualunque distribuzione.
7. **Prefisso degli errori interni di NanoHTTPD** (S2-F9). Un'`IOException` lanciata
   dal parser di NanoHTTPD può arrivare al client con il messaggio dell'eccezione.
8. **Limite di 512 KiB condiviso dei registri skill** (S4-F3). Sessantaquattro skill
   private di 16 KB potrebbero saturare il registro e bloccare i salvataggi del master.
9. **Purge senza attesa dei run di `ToolBroker`** (S1-F2). Il purge annulla i job e i
   run di conversazione dell'utente; i run di strumenti non vengono attesi in modo
   esplicito. Un residuo può restare fino al riavvio, ma l'identità non è più
   raggiungibile da nessuna chiave.

## 6. Verifiche ancora dovute sul telefono

Nessuna voce di questo documento è verificata sul telefono. Prima di dichiarare chiuse
le voci corrette sul host, servono (ogni prova con guardie, backup e l'approvazione
previste per il telefono):

1. Build di release installata: il socket `webview_devtools_remote_*` non deve esistere
   (S1-F3, S3-F3).
2. Anteprima HTML con script di navigazione verso un host di prova: verificare la
   richiesta intercettata con 404 e il selettore file (S3-F1, S3-F2, BH-W11).
3. Parser DOCX/ODT con le feature SAX di Android: un file reale deve passare, un file
   con DOCTYPE deve essere rifiutato (S4-F5).
4. Client LAN lento con socket multipli e richiesta valida successiva: 200 entro il
   budget (S2-F3, BH-W4, BH-W5, S5-F5).
5. Stream `/v1` letto fino alla fine e poi abbandonato: tre richieste successive devono
   essere ammesse (S2-F2).
6. Purge di una chiave revocata con dati di test, poi ricreazione dello stesso nome:
   nessun dato residuo (S1-F2, BH-W6).
7. Template reale con contenuto che contiene token di controllo: nessun turno forgiato
   nei token (S4-F1, S5-F1).
8. Caricamento in streaming e confronto dei logit con `swa_full` (S5-F12, BH-N2).
9. Ricaricamento di un modello con RAM misurata durante lo scambio (BH-N1).
10. Gestione dell'OOM e di `StackOverflowError` su Android: il processo deve restare
    vivo (S2-F1, BH-W3).

## 7. Stato delle esecuzioni

Nella passata successiva alle correzioni `tools/check.sh` completo è stato eseguito con esito 0 e
`tools/build-android.sh assembleDebug assembleDebugAndroidTest lintDebug` con esito 0 (lint: 0 errori).
Il telefono non era collegato: nessun `adb`, nessuna installazione e nessuna inferenza sulla
piattaforma reale. Le voci di questo documento restano quindi «verificato su host» o «aperto»
fino alle prove sul telefono elencate in sezione 6.

## 8. Aggiornamenti dopo la prima stesura (22 novembre, seconda parte)

Esiti verificati sul sorgente congelato con `tools/check.sh` completo (esito 0) e con i test
mirati riportati. Nessuna voce è verificata sul telefono.

| ID | Gravità | Titolo | Stato | Nota e prova host |
| --- | --- | --- | --- | --- |
| G1 | n.d. | Profondità JSON prima del parse per strumenti e modello; polling separato a 600/min; bucket limitati; deadline armata al primo byte; riserva di worker; errori senza messaggi interni | corretto host (harness Android con stub) | `StrictJsonChecks`, `RateLimitPollChecks`, `ConnectionGuardChecks`, `ToolBrokerErrorChecks` |
| G2 | n.d. | Purge atomico (`USER_BUSY`, `USER_DATA_IN_USE`); 409 di nome occupato con id utente; ricevute di ammissione con tetto per utente e master mai rifiutato | corretto host | `UserPurgeChecks`, `ClientIdentityChecks`, `MasterReceiptCapChecks`, `AdmissionChecks` |
| G3 | Media (1 voce), altre n.d. | Provenienza degli URL per `web.fetch`; nomi degli allegati sanificati; handshake MCP ritentato; parser Qwen con limite di chiamate a fine turno; timer dello stream senza chiusura | corretto host | `FetchProvenanceChecks`, `ConversationFetchProvenanceChecks`, `UntrustedBlockChecks`, `McpHandshakeChecks`, `QwenParserLinearChecks`, `StreamWatchChecks` |
| G4 | Alta (1), media (2), bassa (altre) | Memoria al ricaricamento del modello (piano, rilascio, caricamento, rollback); limite messaggi nativo; NULL in `GetStringUTFChars`; limite automatico e contesto minimo; preset | corretto host e compilato | `ModelSwapChecks`, `AutomaticLimitsChecks`, `PresetDefaultsChecks`; `g++ -fsyntax-only` |
| ATK-F1 | Media | Slowloris: otto socket a metà header bloccano il dev server host | aperto sul dev server; mitigato nel percorso Android in codice | Rilievo d'attacco su host; l'harness non usa `ConnectionLimits`. Da provare sul telefono |
| ATK-F2 | Media | Nessuna scadenza di richiesta sul dev server host | aperto sul dev server; `RequestDeadline` nel percorso Android | Come ATK-F1 |
| ATK-F3 | Bassa | `Retry-After` assente nella risposta 429 | corretto host | `HttpHardeningChecks`, verifica HTTP sul dev server |
| ATK-F5 | Bassa | Corpi oltre 65 537 byte troncati e rifiutati come 400 | corretto host e harness Android | Limiti per rotta, 413 `BODY_TOO_LARGE`: `Request body limit checks`, `android_response_checks` |
| ATK-F6 | n.d. (osservazione di prodotto) | Limite di 60/min applicato ai chunk degli allegati | corretto host | Budget dedicato 1200/min con burst 400: `Attachment transfer budget checks` |

## Correzioni host (fuzz GGUF, MCP, skill, anteprima HTML)

Verificato su host con jar di scratch compilato dal workspace (`compile_workspace` con output ridiretto; nessun telefono, nessuna build Android).

- **Anteprima HTML.** Il file salvato ora porta la stessa CSP (`web/html-preview-policy.js`, `portableHtml`). Il frame sandbox blocca click su link esterni e submit di form (`web/sandbox-frame.html`); ancore `#` restano attive. Regressione: `tools/html_preview_checks.mjs` (PASS). Aperto: `img-src` è solo `data:`, non `data: blob:`.
- **MCP.** `mcp.tools` default ASK e gestibile dal master (`McpFindTool.DEFAULT_DECISION`, `AdminRoutes.managedTools`). Ruoli non master: `mcp.tools` e `mcp.call` sono DENY a prescindere dalla regola (`ToolPolicy.masterOnly`, cablato in `NodeRuntime.kt`). Regressione: `McpDiscoveryPolicyChecksKt` (PASS). Aperto: le credenziali MCP restano una per server, condivisa dal master; l'UI web può ancora mostrare `mcp.tools` ai client finché non viene filtrata.
- **Parser GGUF.** Fuzz deterministico (`GgufFuzzChecksKt`, PASS): ogni troncamento della header sintetica, 4000 mutazioni con seed fisso, campi costruiti ad hoc e 200 troncamenti dei primi 4 MiB del modello reale. Nessun Error né successo con dimensioni negative. Aperto: il percorso nativo `streaming-gguf.cpp` usa il parser di llama.cpp, non coperto.
- **Registro skill (BUG-041).** `SkillRegistryChecksKt` PASS (70 controlli): registri danneggiati falliscono in chiusura senza fermare le altre generazioni.
- **Skill del nodo.** Il pulsante Elimina compare solo con un proprietario noto (`web/node-skills-ui.js`). Regressione aggiunta in `tools/node_skills_ui_checks.mjs` (PASS). Il client vede solo skill condivise e proprie (`ModelSkills.visible`, `BuiltinSkills.visible`).
- **Connessioni LAN.** Limite per indirizzo e guardia di lettura: `tools/android_response_checks.sh` exit 0 (guardia di connessione, budget di stream, keep-alive). Il bind `0.0.0.0` resta; l'interruttore "accesso LAN" non è implementato.

Non verificato: build Android, compilazione Android di `NodePreferences.migrateMcpDiscovery` e `NodeRuntime` (codice Android, fuori dal workspace host), telefono.

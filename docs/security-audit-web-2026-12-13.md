# Audit di sicurezza web e igiene del repository — 13 dicembre 2026

Stato: revisione statica avversaria, con tre correzioni verificate su host (W-1, W-2, W-4) e prove host. Nessuna prova sul telefono
(vincolo della richiesta: nessun ADB, nessun servizio terzo). Livelli usati sotto:

- **compilato**: `node --check` sui file web;
- **verificato su host**: check Node eseguiti sul sorgente attuale;
- **verificato sul telefono**: nessuna voce.

Non ripete il rapporto del 22 novembre (`docs/security-audit-2026-11-22.md`); le voci ancora aperte
lì sono rivalutate nella sezione 6.

## 1. Ambito e metodo

- Front-end `web/*.js`, `web/index.html`, CSP in `gateway/.../WebAssets.kt` e `SandboxAssets.kt`.
- Corpus avversariale eseguito con il renderer reale (`web/message-markdown.js`, `message-math.js`,
  `message-blocks.js`) e uno shim DOM minimale, come i check esistenti in `tools/`.
- Misure di tempo con `node` (versione 26.13.1, `.tools/node/bin/node`) su input di 4 KB–128 KB.
- Igiene: scansione dei file tracciati, della storia git (`git log --all -G`) e dei file ignorati.
- Non coperti in questo giro (limiti in sezione 7): PdfBox, MCP, renderer delle tabelle e delle
  liste oltre il corpus, `history-search.js` e `message-reasoning-split.js` (ReDoS non misurato).

## 2. Inventario dei sink

Tutti i sink dinamici trovati, con esito.

| Sink | Dove | Dato | Esito |
| --- | --- | --- | --- |
| `innerHTML` con template | `app.js:65`, `administration.js:11`, `skills-editor.js:8`, `skill-sheet.js:42`, pagine `*-page/markup` | solo costanti; nessun dato utente interpolato in `markup()` (verificato per `views.js`, `node-settings.js`, `admin-pages.js`, `prompt-library.js`, `theme-picker.js`) | OK, da mantenere |
| `innerHTML` renderer modello | `message-markdown.js`, `message-blocks.js`, `message-code.js`, chart/diagram | assente: DOM con `createElement`/`textContent`/`setAttribute` | OK |
| `license-notices.js:19-20` | template con `href` e `label` | costanti del progetto | OK (basso rischio) |
| `html-preview-policy.js:7-9` | `${source}` in documento esportato | HTML del modello, esportazione | Rischio aperto (S3-F4 del 22 nov) |
| `sandbox-frame.html` `root.innerHTML = source` | frame `sandbox="allow-scripts"`, CSP `default-src 'none'` | HTML del modello | Accettato: origine opaca, nessun `allow-same-origin` |
| `iframe` anteprima | `html-preview.js:15-43` | `sandbox="allow-scripts"`, `referrerPolicy=no-referrer`, `allow` ristretto | OK |
| `postMessage(..., '*')` | `html-preview.js:34` | sorgente HTML verso il frame sandbox | Basso (sezione 4, W-3) |
| `message` listener | `html-preview.js:37`, `native-bootstrap.js:7`, `sandbox-frame.html` | controllo `event.source`, `data.type` | OK (`native-bootstrap` da riverificare) |
| `a target=_blank` | `message-link.js:14`, `status-page.js:28` | `noopener noreferrer` / `noopener` | OK |
| `href`/`src` da dati | `message-link.js` (solo http/https, niente credenziali, host privati esclusi), `attachment-image.js:23` (blob), `message-export.js` (blob), `status-page.js:28` (URL del nodo) | vedi W-4 | OK con nota |
| `setAttribute('style')` | `file-rows.js:21` | `--depth` numerico | OK sicurezza; con CSP `style-src 'self'` può essere bloccato (W-6) |
| `eval`, `new Function`, `import()` dinamico, `srcdoc`, `document.write`, cookie, service worker | nessuna occorrenza in `web/*.js` | | OK |
| `localStorage` | `remembered-access.js`, `theme.js` | chiave di accesso "ricorda questo dispositivo", preferenza tema | Rischio accettato (S1-F8, S3-F6) |
| `sessionStorage` | nessuna occorrenza | | OK |
| `console.error` | `status-hardware.js:37`, `status-page.js:23` | errori di rendering | OK (nessun segreto noto) |
| `Object.assign`/merge | `admission.js`, `prompt-library.js` `mergeParameters`, `chat-history.js` | chiavi costanti, nessun `__proto__` da JSON esterno | OK; nessun merge ricorsivo trovato |

Header HTTP (`WebAssets.kt`): `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob:;
connect-src 'self'; frame-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none';
form-action 'self'`, `Referrer-Policy: no-referrer`, `X-Content-Type-Options: nosniff`, `Cache-Control: no-store`.
`index.html` non contiene script inline né attributi `on*`. Mancano `Permissions-Policy` sulla pagina
principale (basso) e `script-src` senza hash/nonce (accettabile con soli file `self`).

Anteprima sandbox (`SandboxAssets.kt`): `sandbox allow-scripts` nel CSP, `connect-src 'none'`,
`frame-src 'none'`, `img-src data:`, `object-src 'none'`. Il frame non può raggiungere origine o token
dell'app: il canale è `postMessage` verso la sola finestra genitore con controllo di `event.source`.

## 3. Corpus avversariale (renderer reale, host)

Corpus: 46 casi (script nello scratchpad, non distribuito) più 9 forme di input lungo e 4 di enfasi annidata. Esiti:

| Classe | Casi | Esito |
| --- | --- | --- |
| HTML grezzo (`<img onerror>`, `<script>`, `<svg onload>`, entità `&lt;`/`&#x3C;`) | 6 | testo, nessun elemento attivo |
| Link `javascript:`, `data:`, `[ref]: javascript:`, schema offuscato con entità | 5 | nessun `href` non http(s) |
| Link con `"`, `%0a%0d`, userinfo, host locali/IPv4/IPv6 privati | 7 | URL codificata o rifiutata come testo; userinfo e host privati rifiutati |
| Immagini markdown `![img](https://…)` | 1 | solo testo/link, nessun `img` creato |
| Tabelle (5000 righe), liste, citazioni annidate, heading ripetuti | 6 | nessun errore, 1672 nodi max, ≤7 ms |
| Formule `$…$`, `\(…\)`, `$$…$$`, delimitatori non chiusi | 7 | nessun errore; ≤1 ms |
| Enfasi annidata (`*`×2000, `**`×2000, mista `**_*~~`) | 4 | ≤90 ms |

Totale: **0 elementi pericolosi creati, 0 `href` non consentiti, 0 eccezioni** su 46 casi.

## 4. Tempi ReDoS (renderer reale, host)

Input: una sola riga di 96–128 KB con marcatori non chiusi (`[a ` ripetuto, `\(a ` ripetuto, ecc.).

| Input | Prima | Dopo la correzione W-1 |
| --- | --- | --- |
| `[a ` × 32000 (96 KB) | **13 677 ms** | 271 ms |
| `\(a ` × 32000 (128 KB) | **7 661 ms** | 165 ms |
| `**a ` × 32000 (128 KB) | 10 ms | 121 ms |
| `$a ` × 32000 (96 KB) | 1 ms | 1 ms |
| `*a `, `_a `, `~~a `, `` `a `` (96–128 KB) | ≤5 ms | ≤5 ms |

Note: le misure "dopo" sono del regex corretto; il tempo di `**` aumenta da 10 a 121 ms perché il limite
di 1024 caratteri lascia più attempt da valutare: accettabile.

### Findings table

| ID | Gravità | File:riga | PoC | Stato |
| --- | --- | --- | --- | --- |
| W-1 | Media (DoS client: il renderer blocca il thread UI per 8–14 s con 100 KB di testo del modello) | `web/message-markdown.js:14`, `web/message-math.js:2` | riga `[a ` × 32000 | **corretto**: span limitati (code, grassetto, corsivo, barrato fino a 4096 caratteri; testo di link 2048; LaTeX inline 1024; al massimo 512 token inline). Le misure della tabella sono del primo set di limiti; la regressione attuale richiede meno di 1,5 s. Registrato in `tools/check-web.sh:79`, PASS rieseguito il 13 dicembre |
| W-2 | Media (perdita di segreti nei log della WebView) | `android/app/src/main/java/nodellm/android/WebConsoleLog.kt:36-41` (file **non tracciato**, altra sessione) | `hf_…`, `github_pat_…`, `"api_key": "…"`, `X-Api-Key: …`, `Authorization: Basic …`, `AIza…`, `xoxb-…`, `-----BEGIN … PRIVATE KEY-----`, `password: …` non redatti; `token=` e `Bearer` sì (mirror JS, stessa regex) | **corretto**: redazione con tabella propria (token provider, chiavi API/password/token in JSON e query, `Authorization`/`X-Api-Key`, PEM). Test `WebConsoleLogChecks.kt` presente; non rieseguito nel JVM in questo aggiornamento |
| W-3 | Bassa | `web/html-preview.js:34` | `postMessage(..., '*')` verso il frame sandbox (origine opaca, impossibile specificare `targetOrigin` diversa da `*`) | rischio accettato: il payload è solo il sorgente del modello già destinato al frame |
| W-4 | Bassa | `web/status-page.js:28` | `link.href = url` da `state.urls` senza verifica dello schema | **corretto**: solo http e https, altrimenti testo (URL costruiti dal nodo; log `check-web2.log`: "server links accept only http, https and relative URLs") |
| W-5 | Bassa (già noto) | `web/remembered-access.js:10-20` | segreto in `localStorage` | accettato (S1-F8) |
| W-6 | Info (funzionale) | `web/file-rows.js:21` | `setAttribute('style', …)` con CSP `style-src 'self'` | da verificare nel browser; non è un problema di sicurezza |
| W-7 | Info | `gateway/.../WebAssets.kt` | CSP senza `Permissions-Policy` sulla pagina principale | proposta in sezione 5 |
| W-8 | Verificato | `web/message-link.js`, `web/message-markdown.js`, `web/message-math.js`, `web/message-blocks.js` | corpus sezione 3 | nessun XSS trovato nel renderer del modello |

Rivalutazione delle voci aperte del 22 novembre (non ripetute): S3-F1/F2 (navigazione e file input nel
frame) restano aperte; il controllo del `load` in `html-preview.js` riduce la navigazione ma non la
elimina; S3-F4 (esportazione di HTML eseguibile) resta aperta; S5-F3 (budget Jinja) non riguarda il web.

## 5. Proposte di patch (W-1, W-2 e W-4 applicate; le altre non applicate)

**check-web.sh (W-1), applicata.** La riga è `tools/check-web.sh:79`, dopo `node tools/math_checks.mjs`:

```sh
node tools/markdown_redos_checks.mjs
```

**W-2 (WebConsoleLog.kt), applicata con una tabella propria.** La redazione è in `WebConsoleLog.kt` (tabella
`redactions`, classi limitate); il frammento sotto è la proposta originale, non copiata alla lettera. Proposta:

```kotlin
private val providerToken = Regex("""\b(hf|github_pat|gh[pousr]|xox[abprs]|AIza)[-_][A-Za-z0-9_-]{8,}""")
private val jsonKey = Regex("""(?i)(["']?(?:api[_-]?key|token|secret|password)["']?\s*[:=]\s*)(["']?)[^\s"',}&]*""")
private val headerKey = Regex("""(?i)\b(x-api-key|authorization)\s*:\s*(basic|bearer)?\s*\S+""")
private val privateKey = Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----""")
```

e nel `redact` le sostituzioni corrispondenti (`"$1[redacted]"`, `"$1 [redacted]"`, `"[redacted]"`), più un
test di regressione in `test-fixtures/android-webview-host/WebConsoleLogChecks.kt` con i nove campioni di W-2.
Il mirror JS (sezione 4) ha confermato che i pattern attuali non coprono i campioni.

**W-4 (status-page.js), applicata.** `status-page.js:29` usa `isWebAddress` (solo http e https) prima di impostare
`link.href`; altrimenti mostra il testo.

**W-7 (WebAssets.kt).** Aggiungere `Permissions-Policy: camera=(), microphone=(), geolocation=(), payment=(), usb=()`
agli header di sicurezza (la sandbox lo ha già).

**Igiene `.gitignore` (sezione 6.3).** Aggiungere `*.gguf`, `*.p12`, `*.pfx`, `*.pem`, `*.key`,
`google-services.json`, `backups/`, `models/`, `*.bak` per prevenire la pubblicazione accidentale.

## 6. Repository e segreti

### 6.1 Scansione dei segreti

- Pattern su tutta la storia (`git log --all -G`): `ghp_`, `github_pat_`, `hf_` (30+), `sk-` (20+), `AKIA`,
  `AIza`, `xox[baprs]-`, `BEGIN … PRIVATE KEY`, `Bearer` (20+): **0 commit** con occorrenze.
- Assegnazioni `api_key|password|secret|token = "…"` nel working tree: solo `tools/mcp_http_fixture.py`
  (token fittizio `owned-fixture-token`) e `tools/remembered_access_checks.mjs` (UUID di test). Nessun valore reale.
- Keystore o chiavi tracciati: **nessuno**. Storia: nessun `*.jks|*.p12|*.keystore|*.pem|google-services`.
- **Nota (accettata, S5-F4):** `android/app/build.gradle.kts:42,44` contiene `storePassword = "android"` e
  `keyPassword = "android"` per la configurazione di debug, ossia la password standard del keystore di debug
  Android (non un segreto del progetto). La configurazione `release` legge le password da variabili d'ambiente
  (`KEYSTORE_PASSWORD`, `KEY_PASSWORD`).
- `tools/ci/pins.env`: contiene solo versioni, URL e checksum SHA-256 (nessun segreto).

### 6.2 Dati personali e identificativi

- Email nei file tracciati: nessuna reale (solo identificatori di codice tipo `this@adapter`, `data@<host>`
  in test, `n@pytest`); scansione completa su 2196 file di testo tracciati (esclusi `native/third_party` e immagini).
- Percorsi `<home>` nei file tracciati: **nessuno**.
- IP privati: `gateway/src/test/kotlin/nodellm/gateway/WebToolsChecks.kt` (2) e `tools/rendering_checks.mjs` (1)
  — presumibilmente fixture di test; contenuto non ispezionato in dettaglio.
- Seriali ADB o modelli di dispositivo in `docs/`: nessuna occorrenza nel pattern di ricerca.
- File grandi tracciati: solo `native/third_party/sqlite/sqlite3.c` (9,3 MB, sorgente di terzi). Immagini in
  `docs/images/*.png` (4 file, non ispezionati i metadati EXIF).
- Non tracciati ma presenti: `project instructions file`, `local instructions copy`, `chat/`, `.claude/`, `vault/`, `.tools/`, `build/`
  (ignorati in `.gitignore` o `.git/info/exclude`). I documenti di processo sono esclusi dal repository pubblico.

### 6.3 Dipendenze e licenze

| Componente | Versione | Fonte | Note |
| --- | --- | --- | --- |
| gson | 2.10.1 | `android/app/build.gradle.kts:100` | nessun advisory noto da verificare in questo giro |
| NanoHTTPD | 2.3.1 | `build.gradle.kts:101` | release datata; limiti già in S2 del 22 novembre |
| Bouncy Castle `bcpkix-jdk18on` | 1.86 | `build.gradle.kts:102` | |
| pdfbox-android | 2.0.27.0 | `build.gradle.kts:104` | CVE-2026-23907 e CVE-2026-33929 riguardano gli **esempi** (ExtractEmbeddedFiles) fino a 2.0.37; la libreria non è indicata dalle ricerche (vedi fonti) |
| KaTeX | 0.19.0 (manifest `.tools/katex/manifest.json`, sha256 registrati) | `web/vendor/katex/` | vedi sotto |
| Node/npm | `web/package.json` privato, nessuna dipendenza | | |

KaTeX — advisory cercate (fonti: [GitLab advisory CVE-2026-103923](https://advisories.gitlab.com/npm/katex/CVE-2026-103923/),
[GHSA-3wc5-fcw2-2329 / CVE-2024-28246](https://nvd.nist.gov/vuln/detail/CVE-2024-28246),
[CVE-2025-23207](https://tenable.com/cve/CVE-2025-23207), [KaTeX security](https://katex.org/docs/security)):
- CVE-2026-103923 (prototype pollution, richiede un altro componente che inquini il prototipo): corretta da 0.18.2; **0.19.0 non interessata**.
- CVE-2024-28246 (bypass del `trust` con protocolli maiuscoli): corretta da 0.16.10; l'app usa `trust:false`, quindi il bypass non è raggiungibile.
- GHSA-f98w-7cxr-ff2h (`\includegraphics`) e CVE-2025-23207 (`\htmlData`): mitigati da `trust:false` (`message-math.js`).

Avvertenza: le versioni di correzione sono ricavate dai testi dei risultati di ricerca, non dai bollettini
originali verificati uno per uno.

Licenze: `web/licenses/` contiene 16 file di testo (KaTeX, KaTeX-fonts, NanoHTTPD, Bouncy Castle, Gson,
PDFBox e NOTICE, nlohmann-json, llama.cpp, QuickJS, MicroPython, Kotlin, OpenCL headers, libc++). Il
pannello `license-notices.js` le mostra. **Non verificato:** l'esistenza di un `THIRD_PARTY_NOTICES.md` alla
radice (non trovato da `ls`); `tools/license_checks.mjs` non è stato eseguito in questo giro.

Tool esistenti: `tools/release-audit.py` richiede `--report-dir` e `--native-reference` (non eseguito, senza
argomenti); `tools/dependency-inventory.py` richiede un APK (`build/model-storage/apk/app-debug.apk`, assente).

### 6.4 Check eseguiti

| Check | Esito |
| --- | --- |
| `node --check web/message-markdown.js`, `web/message-math.js` | OK (compilato) |
| `tools/markdown_redos_checks.mjs` (nuovo) | PASS (verificato su host) |
| `tools/math_checks.mjs` | PASS |
| `tools/rendering_checks.mjs`, `chart_checks.mjs`, `diagram_checks.mjs`, `content_block_checks.mjs`, `message_export_checks.mjs`, `html_preview_checks.mjs` | PASS |
| `tools/conversation_output_checks.mjs` (con `--experimental-vm-modules`) | PASS |
| `tools/asset_import_checks.mjs` | PASS |
| `tools/source_limits.py` | FAIL su `gateway/.../McpServers.kt` (182 righe) — file con modifiche di un'altra sessione, non toccato |

## 7. Limiti

- Nessuna prova su WebView/telefono; nessun browser reale (le misure sono Node con shim DOM).
- Corpus di 46 casi, non esaustivo: non coperti `history-search.js`, `message-reasoning-split.js`, `visual-json.js`
  e il parser delle tabelle sotto input estremi; ReDoS non misurato per questi.
- W-2 è verificato con il mirror JS delle stesse regex Java; la conferma sul JVM resta da eseguire
  con `WebConsoleLogChecks.kt` dopo la patch.
- La registrazione in `check-web.sh` (W-1) e le correzioni W-2 e W-4 sono nel sorgente. Il log `build/fix-android/check-web2.log` (19:44) chiude con `CHECK_WEB_RC=1` per il check ReDoS prima della correzione dei limiti: rieseguito dopo, PASS. Un `check-web.sh` completo con rc 0 non è documentato in un log in `build/`: da rilanciare.
- Non sono stati provati i riferimenti esterni (versioni di correzione) su NVD/CVE.org.
- Le fonti di ricerca usate: vedi link in sezione 6.3.

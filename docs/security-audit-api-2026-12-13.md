# Audit avversariale delle API e del gateway HTTP(S) — 13 dicembre 2026

Stato: revisione con prove su host (JVM in-process e dev server locale su loopback).
Nessuna prova sul telefono: il telefono non è stato toccato (nessun ADB). Le voci sono
quindi in uno di questi livelli, da leggere separatamente:

- **verificato su host**: eseguito sul sorgente attuale con il jar privato
  `build/sec-api/host.jar`;
- **analisi statica**: letto nel sorgente, non eseguito;
- **da verificare sul telefono**: nessuna voce di questo documento.

Il documento completa [security-audit-2026-11-22.md](security-audit-2026-11-22.md) e non
ripete i rilievi già chiusi: vengono ricontrollati solo quelli toccati dall'attacco
(Host/Origin, slowloris, JSON profondo, parser dei numeri, chiavi).

## 1. Modello di minaccia

Asset:

| Asset | Dove vive | Protezione attesa |
| --- | --- | --- |
| Canale master (sul telefono) | `Gateway.nativeDispatch`, `/api/admin*`, `/api/status` | solo `Channel.NATIVE` con `Role.MASTER` |
| Chiavi API client | `KeyRegistry` (solo digest SHA-256) | 256 bit casuali, confronto a tempo costante, scadenza, revoca, sospensione |
| Chat, progetti, allegati, job, immagini, tool run di un utente | `UserWorkspace`, `AttachmentStore`, `JobEngine`, `ToolBroker` | isolamento per `userId` |
| Risorse del nodo (coda, RAM, thread, disco) | `QueuePolicy`, `RequestRateLimiter`, pool HTTP | limiti per richiesta, per chiave e globali |
| File dei modelli e stato del nodo | cartelle private dell'app | nessun accesso via HTTP |
| Esecuzione di strumenti e sandbox | `ToolBroker`, `SandboxRoutes` | policy del nodo, nessun permesso concesso da modelli, documenti o server esterni |

Attaccanti considerati:

1. host non autenticato sulla LAN (nessuna chiave);
2. client con chiave valida a privilegi bassi (scope `jobs:read` senza `inference:submit`);
3. chiave scaduta, revocata, sospesa, o contraffatta;
4. utente B con una propria chiave che tenta di leggere o modificare dati di utente A;
5. pagina web malevola in un browser della LAN (CSRF, DNS rebinding, origine incrociata);
6. client HTTP malformato (framing, header duplicati, JSON ostile, percorsi codificati).

Superfici lette e non eseguite: SSRF tramite URL (web fetch, MCP, Hugging Face, aggiornamento
app, ricerca immagini), TLS del telefono, adattatore NanoHTTPD del telefono.

## 2. Ambiente e strumenti

- Jar privato: `build/sec-api/host.jar`, compilato con `NODELLM_HOST_JAR=build/sec-api/host.jar
  bash -c 'source tools/compiler-env.sh && compile_workspace'` (esito 0, `unzip -t` integro).
- Harness di autorizzazione: JVM in-process, `Gateway` con le stesse dipendenze del dev server
  più allegati, knowledge base e `FixtureModel` (nessuna inferenza). Chiavi in ogni stato:
  attiva per utente A e B, sola lettura (`jobs:read`), scaduta, revocata, sospesa, contraffatta,
  assente e via `x-api-key`. Codice conservato fuori dal repository (scratchpad della sessione).
- Harness di trasporto: Python con socket grezzi contro il dev server (`--root
  build/sec-api/devroot --port 0 --fixture-model tools`, solo 127.0.0.1). Il root privato
  evita di scrivere `build/dev-address` e `build/dev-user-key` usati da altri.
- Nessun traffico verso host esterni o verso la LAN.

## 3. Matrice di autorizzazione (verificata su host)

Generata dal codice: 142 route distinte, 9 stati di chiave, 1287 casi.

| Gruppo | Attesa | Esito |
| --- | --- | --- |
| nessuna chiave / contraffatta | 401 `UNAUTHORIZED` | tutti PASS |
| scaduta / revocata / sospesa | 401 `KEY_EXPIRED` / `KEY_REVOKED` / `KEY_SUSPENDED` | tutti PASS |
| chiave valida via `x-api-key` | come Bearer | PASS |
| `/api/admin*` e `/api/status` da chiave utente | 403 `NATIVE_MASTER_REQUIRED` | tutti PASS |
| sola lettura su rotte workspace, allegati, job, prompt, profilo, MCP | 403 `SCOPE_REQUIRED` | PASS |
| utente B su risorse di A (lettura, elenco, contenuto) | nessun dato di A nella risposta | 0 fuoriuscite |
| rotte non cablate nel dev server (conversazioni, immagini) | 503 `*_UNAVAILABLE` | 36 casi, non eseguiti |

Totale: **1251 PASS, 0 FAIL, 36 non eseguiti** (503 per dipendenze non cablate nel dev server).

Mutazioni incrociate (14 passi, un processo): utente B prova PATCH, DELETE, archivio,
sostituzione delle skill, cancellazione in blocco e DELETE/GET di job, allegati, progetti e chat
di A. Esito: **0 fallimenti**; dopo le mutazioni A legge ancora chat, progetto, allegato e job,
con titolo invariato.

Copertura delle rotte (`routes_diff`): 88 letterali `/api`, `/v1`, `/mcp` estratti dal codice
di `gateway`, `host` e dei server Android. Dopo aver completato la tabella, restano 4 voci che
non sono rotte: due espressioni regolari, un asset statico (`/mcp-ui.js`) e una voce già
coperta da `files/write` e dal percorso dei chunk. **Nessuna rotta del codice manca dalla
tabella.**

Verifica diretta del rifiuto prima della lettura del corpo: `ApiRoutes.handle` chiama
`gateway.rejection(...)` prima di `readBody`; con chiave non valida il corpo non viene letto.

## 4. Trasporto e input (dev server, verificato su host)

Esecuzione completa del 13 dicembre: 89 controlli. Le sezioni di Host/Origin, framing,
JSON, traversal e header di risposta sono state eseguite con il test corretto; i due errori
del primo giro erano bug del test (richieste senza `Content-Length`, Host vuoto sostituito dal
default) e sono stati corretti. La sezione di rate limit è stata spostata in fondo con una
finestra di 61 s. Nell'ultima esecuzione completa le sezioni 1-5 hanno dato 62 PASS, 10 INFO e
3 FAIL (F-02 e F-03). Il dev server si è arrestato a metà esecuzione (file `dev-address`
rimosso dal suo shutdown hook; causa non accertata), quindi la sezione 6 e il rate limit non
sono stati completati in quella run. Le sezioni 5-7 e il rate limit risultano dalla run
precedente, con tutti PASS salvo i rilievi sotto.

| Area | Casi | Esito |
| --- | --- | --- |
| Host (DNS rebinding): evil, IP senza porta, localhost, suffisso, IPv6, duplicato con primo evil | 7 | PASS, 403 `HOST_REJECTED` |
| Origin: estranea, `null`, https, origine con percorso; CORS preflight | 5 | PASS, 403 `ORIGIN_REJECTED`; nessun `Access-Control-Allow-*` |
| Credenziali solo in `Authorization`: query, cookie, Basic | 3 | PASS, 401; nessun `Set-Cookie` |
| Intestazioni spurie (`X-Forwarded-For`, `X-Role`, `X-NodeLLM-Channel`) su route native | 3 | PASS, 403 invariato |
| Framing: `Content-Length` negativo, `CL`+`TE` con richiesta annidata | 3 | PASS: 400, la seconda richiesta non viene eseguita |
| JSON: UTF-8 non valido, nesting 10 000, 1e400, 10^30, NaN, Infinity, chiavi duplicate, campi ignoti, NUL, surrogato solo, corpo vuoto | 12 | PASS, 400 `INVALID_REQUEST` o `JSON_TOO_DEEP` |
| Content-Type errato su `/api/jobs` | 1 | PASS, 415 |
| Traversal statico (`../`, `%2e%2e`, `\`, NUL, maiuscole, 4000 caratteri) | 11 | PASS, 404 o 400, nessuna fuoriuscita |
| Traversal su progetti e allegati | 6 | PASS dove attivi; allegati 503 nel dev server (non cablati) |
| Varianti di percorso (`/API/`, slash finale, `%20`, `/api//`) | 6 | PASS, 404; decodifica percentuale vedi F-04 |
| Method override (header e query) | 2 | PASS, nessun effetto |
| Header di risposta su risposte autenticate | 6 | PASS: `Cache-Control: no-store`, `nosniff`, `Referrer-Policy: no-referrer`, CSP con `frame-ancestors 'none'`, `base-uri 'none'` |
| Errori senza percorsi, stack trace o nomi di classi | 1 gruppo | PASS, 0 perdite su 5 risposte d'errore |
| Corpo oltre limite (1 MiB su `/api/jobs`) | 1 | FAIL: nessuna risposta leggibile (F-02) |
| Corpo oltre limite con chiave errata | 1 | FAIL: nessuna risposta leggibile (F-02) |
| Header di 100 KiB | 1 | FAIL: accettato (F-03) |
| Slowloris: 10 socket a metà header | 1 | confermato: la richiesta successiva non riceve risposta (F-01), il server si riprende a socket chiusi |
| Limite per chiave (60/min) con `Retry-After` | 2 | PASS: 429 con `Retry-After: 1` (eseguito in fondo, finestra attesa) |

Esiti non fallo di rilievo: `Bearer` minuscolo rifiutato (401, rigoroso); `x-api-key` accettato
come alias documentato; HTTP/1.0 servito; TRACE senza eco delle credenziali; nessun `Location`
nelle risposte API.

## 5. Rilievi

Gravità secondo impatto sul telefono (il dev server è solo host). Nessun rilievo High o
Critical è stato confermato: **nessuna correzione è stata applicata in questo giro** e non
servono test di regressione nuovi oltre alla matrice.

| ID | Gravità | Rotta / file | PoC | Stato |
| --- | --- | --- | --- | --- |
| F-01 | Media (dev server); già ATK-F1 | `host/.../DevServer.kt`, pool da 8 thread | 10 socket con header incompleto: una richiesta valida successiva non riceve risposta; si recupera chiudendo i socket | Dev server: aperto (non modificato). Fixture NanoHTTPD del telefono, verificato su host (`ConnectionGuardChecks`): socket a metà header chiusi entro il budget di lettura, poi richiesta valida servita; il limite per indirizzo (6 socket) rifiuta gli altri. Sul telefono: da verificare |
| F-02 | Bassa | `AndroidServer.kt` (`unread`, `closeConnection(true)`), `ApiRoutes.kt` | corpo oltre il limite o chiave errata: il server risponde e chiude con dati non letti; il client riceve reset e perde il 413/401 | Corretto sul fixture NanoHTTPD, verificato su host: `AndroidServer.unread` legge fino a 64 KiB del corpo dichiarato prima di chiudere (`UnreadBodyChecks`: prima 61.910 di 70.000 byte ancora da leggere, dopo al massimo 4.464; 401 e 413 ricevuti su socket loopback). Il reset del client non si riproduce su loopback Linux, neanche prima della correzione. Sul telefono: da verificare |
| F-03 | Bassa | `DevServer.kt` (com.sun) | header di 100 KiB accettato | solo dev server; proposta: limite di riga nel dev server. Sul telefono NanoHTTPD: da verificare |
| F-04 | Informativa (parità) | `DevServer.kt` usa `requestURI.path` decodificato, Android `session.uri` grezzo | `/api/%73ession` → 200 sul dev server, 404 sul telefono | Verificato sul fixture NanoHTTPD, su host: `GET /api/%73ession` ottiene 200, come `/api/session`, perché NanoHTTPD 2.3.1 decodifica il percorso prima di `serve()`; il caso `/%61pi/jobs` in `KeepAliveChecks` (401) lo prova. La differenza di 404 sul telefono non si riproduce sul fixture. Dev server non modificato. Sul telefono: da verificare |
| F-05 | Informativa | `Gateway.credential`, `DevServer` | due `Authorization`: vince la prima | nessun impatto noto; comportamento di NanoHTTPD sul telefono da verificare |
| F-06 | Bassa | `WebAssets.securityHeaders` | nessun HSTS sul canale HTTPS | proposta: `Strict-Transport-Security` solo sul telefono, dopo la fiducia nel certificato locale |
| F-07 | Bassa (analisi statica) | `McpClient.kt`, `HubHttp.kt`, `AppUpdateManager.kt` | URL MCP scelto dal master, non filtrato verso reti private (per scelta); HF e GitHub hanno allowlist per host ma senza pinning DNS | Parzialmente corretto: `HubHttp` usa ora `PublicAddress.isPublic`, lo stesso predicato di `PublicHttps` (include 100.64/10 e fc00::/7; `PublicAddressChecks`). Restano aperti: `HubHttp` non fissa l'indirizzo DNS verificato (risoluzione separata alla connessione); MCP scelto dal master per scelta. `PublicHttps` (anche per l'aggiornamento app) si connette all'indirizzo verificato. Da documentare |
| F-08 | Informativa | `Gateway.kt` (`x-api-key`) | alias documentato di Bearer | nessuna azione |

SSRF (analisi statica, nessun test di rete esterno):

- `PublicHttps` accetta solo `https` sulla porta 443, senza `userinfo`, risolve una volta,
  verifica che **tutti** gli indirizzi siano pubblici, si connette all'indirizzo verificato
  (nessun rebinding nello stesso tentativo), verifica l'host nel certificato e rivalida ogni
  redirect (massimo 4). Indirizzi privati, loopback, link-local, multicast, CGNAT, IPv6 ULA e
  NAT64 sono esclusi. Esito: **nessun bypass trovato in lettura**.
- `BrowserEgress` aggiunge il rifiuto dei nomi locali per convenzione.
- `web.search` e `image.search` usano host fissi con query codificata; le URL dei risultati
  passano da `PublicHttps.validate`.
- `HubHttp` e `AppUpdateManager` seguono i redirect a mano e controllano l'host a ogni salto.

TLS (analisi statica, nessuna prova sul telefono): `TlsParameters` seleziona TLS 1.3 e 1.2 e
solo suite AEAD con segretezza in avanti; in assenza di intersezione usa i default della
piattaforma. Il socket è in modalità server senza autenticazione client.

## 6. Non verificato qui: prove da eseguire con il telefono o con una LAN reale

Non eseguito, per vincolo del lavoro (nessun ADB, nessun traffico esterno o LAN):

1. Adattatore NanoHTTPD del telefono: limiti di header, gestione di `Host`/`Authorization`
   duplicati, comportamento di chiusura con corpo non letto (F-02, F-03, F-05). Comando:
   `python3 tools/https-target-checks.py` con il dispositivo collegato (usare il seriale del
   proprio ambiente, non fissato nel codice).
2. Slowloris sul telefono: 10 socket a metà header, poi una richiesta valida entro il budget
   (F-01). Comando: `tools/android_response_checks.sh` e `tools/android_tls_checks.sh`.
3. TLS del telefono: versioni, suite, impronta del certificato, nessun HSTS (F-06). Comando:
   `tools/android_tls_checks.sh`.
4. Stream SSE: client che non legge, connessioni di massa, chiusura a 30 s (documentato in
   `api.md`). Nessun test eseguito: richiede il telefono con inferenza reale.
5. Coda e priorità: il master deve passare davanti a una chiave che satura la coda; un solo
   client non deve affamare gli altri. Test di scheduler in `core` non rieseguiti in questo giro.
   Comando: `tools/check.sh` (con le suite del core).
6. Rotte con dipendenze non cablate nel dev server (conversazioni, immagini, allegati):
   eseguire la matrice sul telefono o con un `Gateway` completo.
7. Esaurimento risorse (memoria, thread, descrittori, disco) con payload limitati: solo
   sul telefono, con il monitor di memoria.
8. Tempi di confronto della chiave: `MessageDigest.isEqual` è a tempo costante e la ricerca
   per UUID non è segreta, quindi nessun canale laterale noto; nessuna misura statistica fatta.
9. DNS rebinding sul telefono: la lista degli host ammessi viene dagli indirizzi del nodo;
   verificare con un nome di prova su rete controllata.
10. Cookie e token nel browser della LAN: `localStorage` con chiave (rischio accettato in
    `browser-access.md`); nessun test di archiviazione nel browser.

## 7. Riproduzione

```bash
NODELLM_HOST_JAR=build/sec-api/host.jar bash -c 'source tools/compiler-env.sh && compile_workspace'
# Dev server su root privato (non tocca build/dev-address del lavoro condiviso):
mkdir -p build/sec-api/devroot/build && ln -sfn "$PWD/web" build/sec-api/devroot/web
java -cp "build/sec-api/host.jar:<kotlin-stdlib>:<gson>" nodellm.host.DevServerKt \
  --root build/sec-api/devroot --port 0 --fixture-model tools
# Poi: transport.py legge build/sec-api/devroot/build/dev-address e dev-user-key.
```

Limiti dichiarati: la matrice gira in-process con `FixtureModel` (nessuna inferenza); le rotte
non cablate restano non eseguite; i test di trasporto girano sul dev server, non sul
NanoHTTPD del telefono. Le conclusioni sul telefono sono ipotesi fino alle prove del punto 6.

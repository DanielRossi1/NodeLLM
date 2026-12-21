# Strumenti del modello ispirati a Unsloth Studio (richiesta del 17 ottobre)

Richiesta: tutti gli strumenti dell'elenco di Unsloth Studio tranne `terminal` (shell senza root = fuori dalle sandbox
e dalle policy) e `view_image` (serve un runtime vision non ancora presente). Preserve thinking: il ragionamento resta
dentro una run fra una chiamata e l'altra; dai turni conclusi viene tolto quando si continua (`ReasoningText`).

| Unsloth | NodeLLM | Host | Telefono (MiniCPM5 2.6B) |
| --- | --- | --- | --- |
| python | `python.execute` (MicroPython, senza librerie) | PASS | PASS (storico) |
| web_search | `web.search` + `web.fetch` | PASS | usati dalla ricerca |
| read_skill | `skills.read` (indice nel prompt, testo su richiesta) | PASS | PASS |
| edit_file | `project.edit_file`: un solo passaggio esatto, sotto lock, approvazione | PASS | PASS (read→edit, 1,9 min) |
| search_conversation | `chat.search`, solo con turni archiviati fuori dalla richiesta | PASS | PASS (dal contesto) |
| create_skill | `skills.create`, non è un default: offerto solo se la policy è ALLOW o il turno chiede di salvare una skill; policy ASK altrimenti | PASS | PASS |
| search_knowledge_base | libreria per utente + `knowledge.search` BM25 con citazioni | PASS | PASS (850 €, giorno 5) |
| render_html | blocchi ```html in iframe opaco, avvio esplicito (UI) | PASS | PASS |
| deep_research | web.search+web.fetch, 16 passi, 12 chiamate; tool chiusi e risposta finale se i risultati si ripetono | PASS | PASS (3 fonti, 10,6 min) |
| MCP | client Streamable HTTP, server del master, token nel Keystore; resources/prompts in lettura | PASS (+ loopback) | PASS (DeepWiki) da un run precedente sul telefono, non riprodotto nella build attuale: vedi "MCP status 14 Dec 2026" |
| image search | `web.images` Openverse senza chiave, URL pubblici validati | PASS host (fake provider) | PASS probe in-app (rete reale, approvazione master) |
| run skill | `skills.run`: attiva una guida elencata per il task corrente, stesso budget di `skills.read` | PASS host | PASS probe in-app |
| grafici/schemi | tool `chart.create`/`diagram.create` validati dal broker; fallback blocchi ```chart/```diagram | PASS renderer/host | PASS in-app: ChatTask ha chiamato `chart.create`; qualità residua aperta su altri casi |
| memoria Work | `AGENTS.md` e file d'istruzioni nel contesto; regole in harness di sistema | PASS | PASS |
| salva/condividi | menu Save/Share sotto grafici (bar, line, pie), schemi e HTML: PNG, SVG statico o sorgente JSON/HTML | PASS host (17 dic.) | PNG barre V11 write/reopen/receiver PASS; SVG, JSON, line, pie, diagramma e HTML sul telefono da verificare (vedi sotto) |

## Salvataggio e condivisione (richiesta del 17 ottobre)

In chat grafici e schemi restano SVG interattivi. Il menu sotto ogni grafico o schema (`web/message-export.js`) sceglie
il formato, ed è indicato se è un'immagine statica o il sorgente:
- Image (PNG) · static picture: titolo, unità, grafico, legenda, scala 2×–3× secondo il rapporto di pixel del
  dispositivo, al massimo 4096 px sul lato lungo, sullo sfondo del tema;
- Vector (SVG) · static picture: stesso layout (`web/visual-export.js`), stili inline, nessun script né riferimento esterno;
  il testo usa i font di sistema, non i font incorporati dell'app;
- Source (JSON) · editable source: il testo del blocco ```chart o ```diagram, così come il modello l'ha scritto.
Per HTML: Source (HTML) · editable source, il file della pagina.
Verifica host del 17 dicembre: `tools/visual_export_checks.mjs`, `tools/message_export_checks.mjs`,
`tools/visual_export_browser_checks.py` (Firefox, PNG e SVG per bar, line, pie e diagram in due temi), `ExportFilesChecks`.
Telefono ancora da verificare: menu su dispositivo per ciascun formato e tipo, apertura di SVG e JSON in altre app. Il file si genera solo al click di Save o Share.
Tutti i tipi di grafico (bar, line, pie) e lo schema (diagram) usano lo stesso percorso di layout, quindi PNG e SVG
hanno le stesse dimensioni (PNG al doppio). `ExportFiles` ammette `application/json` (estensione `json`). Telefono: Save apre il selettore
documenti di sistema (nessun permesso di archiviazione), Share una copia privata in `cache/shared/<uuid>/` servita
in sola lettura da `SharedFileProvider` all'app scelta, per un'ora. Browser LAN: download, o condivisione del browser
se accetta file. Tipi ammessi: PNG (firma verificata), SVG, JSON, HTML, CSV, testo; ≤ 8 MiB; nome ripulito
(`ExportFiles`). La CSP della pagina ammette `img-src 'self' blob:` (solo URL creati dalla pagina). Per l'HTML si
esporta il sorgente come file, non un'immagine dell'anteprima.

18ottobre: `build/export-target/validation.json` verifica sul V11 installato
Save confermato, riapertura con selettore Android e ricezione da app controllata
indipendente senza rete/permessi. Un PNG di barre reali,1376×852/44031byte,
copie identiche, URI read-only/UID non scelto respinto, SVG/tap preservati.
File UUID/MediaStore/cache/receiver rimossi; nessun invio a terzi. Le prove
storiche di sola apertura/annullamento dei selettori restano scope distinti.
Non equivale a certificazione di ogni formato o applicazione destinataria.

## Bug trovati sul telefono il 17 ottobre e corretti (ciascuno con regressione)

- Renderer nativo: massimo 8 schemi strumenti (core 12, catalogo 12): Work con edit_file falliva. Limite unico 24
  (`MAXIMUM_TOOLS_PER_REQUEST` / `kMaximumTools`, controllo di uguaglianza in `template_checks.py`).
- Driver: schemi rimossi dopo 6 chiamate anche con il budget di 12 della ricerca (`ToolBudgetChecks`).
- Argomenti rifiutati in validazione e strumenti inventati ("bash") chiudevano la run ("Invalid UUID", "denied by
  master"): ora tornano al modello come risultato fallito, nulla eseguito, al più 2 correzioni.
- Gson con escape HTML nei risultati letti dal modello (`totale = 0`): `ModelJson` senza escape.
- `chat.search` usato 5 volte in una chat nuova; `skills.create` mai offerto; libreria documenti ignota al modello.
- Ogni passo di una run rielaborava tutto il prompt: riuso del prefisso KV per lo stesso utente
  ([prompt-cache.md](prompt-cache.md)), 3,2 s contro 68 s sulla stessa continuazione.
- MCP: `readNBytes` (API 33), paginazione senza fine, SSE letto fino a EOF, ordine registro/vault; ModelSkills oltre
  512 KiB; Share che diceva "Shared" anche se il menu non si apriva.

## MCP status 14 Dec 2026

- Trasporto: solo Streamable HTTP(S) (`McpClient.kt`). Niente stdio, niente OAuth.
- Schemi offerti al modello: solo `mcp.tools` (elenco e argomenti) e `mcp.call` (chiamata; risorse con
  `resource:read`, prompt con `prompt:get`). Policy predefinita ASK per entrambi (`NodeRuntime.kt`).
- Server: aggiunti disabilitati; il fallimento di discovery usa la cache negativa 60/120/300 s; 401 e 403 sono
  riportati come "refused" con testo che chiede il token.
- Host (verifica finale del 14 dicembre: `tools/check.sh` completo CHECK_EXIT=0, log `build/check-full-20261214f.log`; check di wire HTTP/SSE su server finto, senza Android): `McpLoopChecks` contro un server MCP finto su loopback (elenco, chiamata, isError, risposta malformata,
  risposta troppo grande, lenta, server giù, token rifiutato, approvazione ASK e DENY). `ToolLaneChecks`: una chiamata
  MCP che non riceve risposta non blocca `code.run` né `user.ask`; stop e cancel raggiungono il tool; close non lascia thread.
- Telefono: NON verificato, anche con l'APK del 14 dicembre (`fb6fc5a8…`). Nessun server MCP è configurato sul dispositivo di prova.
- Passi UI (Amministrazione, sezione MCP, `web/mcp-ui.js`): 1) nome, URL HTTPS e token opzionale; 2) "Refresh servers";
  3) "Enable server"; 4) in Chat, pulsante + poi MCP; 5) approvazione sul telefono.
- Nota: il suggerimento per 401/403 e per server irraggiungibile ora dice "Refresh servers", come il pulsante; `tools/mcp_admin_ui_checks.mjs` lo verifica.

## Ritocchi strumenti 15 dicembre 2026

- Puntatore grafico (`VisualFormatting.POINTER`): condizionale tramite `VisualPointerRequest`; offerto con chart o diagram oppure se il turno cita grafico, diagramma o termini equivalenti. Alla prima menzione in una conversazione la cache del prefisso si rompe una volta; il caso «sola menzione» non è in `PrefixSignature` e il ripristino dello snapshot nativo non è stato provato sul telefono.
- `web.fetch`: regola «prima l'URL» quando l'utente fornisce un URL (circa +120 caratteri con gli strumenti offerti).
- `web.search`: descrizione più breve, con «If unsure whether a fact is current, search.» (+18 caratteri). Efficacia sul modello reale non misurata.
- Verifica host: `tools/check.sh` completo CHECK_EXIT=0 (log `build/check-full-20261214h.log`). Telefono: grafico con scheda e azioni verificato; regola URL e `web.search` non misurati.

## Calcolo nella chat predefinita 16 dicembre 2026

- `math.calc`: strumento di sola lettura nella chat predefinita, permesso ALLOW, input fino a 200 caratteri; riusa il valutatore
  BigDecimal di `Calculator.kt`. `DefaultChatTools.ALWAYS` = `skills.read`, `user.ask`, `math.calc`; firma del prefisso `prefix-signature-7`.
  Costo: +239 caratteri per turno (3228 → 3467).
- Verifica host: `MathRubricChecksKt` (la regola di calcolo nomina `math.calc` solo se offerto; il set della chat predefinita è quello sopra).
- Telefono: vedi «math.calc sul telefono, 16 dicembre 2026 (seconda parte)» più sotto.
- Il server integrato «Built-in tools» conserva `calc`: il duplicato va rimosso (pianificato, non fatto).

## math.calc sul telefono, 16 dicembre 2026 (seconda parte)

- Telefono, n=5, Web OFF, effort basso, strumenti `skills.read`, `user.ask`, `math.calc`, una nuova chat per prova, nessun tentativo ripetuto.
  Chiamate dello strumento: 1 su 5 (17×23 → 391, scheda Calculator vista; nessuna riga di log esplicita, il dato è dedotto dalla scheda).
  Risposte corrette: 3 su 5 (17×23, 987/7 → 141, (45+55)×3 → 300). Errate: 1234+5678 → 18012 e 15% di 240 → 144.
  Quattro risposte su cinque sono arrivate senza chiamata di strumento.
- Host (proxy, modello Ternary-Bonsai-2-2B Q2_0, greedy, 20 casi di calcolo e 20 negativi in `tools/tool-choice-cases.json`):
  baseline 16/20 chiamate corrette e 2/20 chiamate false; quattro varianti del testo 16–17/20 con le stesse 2 chiamate false.
  Nessuna variante supera il rumore; i testi non sono cambiati.
- Conclusione: limite del modello piccolo, non un bug dell'app. Lo strumento è corretto e disponibile. Opzioni per il titolare:
  non forzare la chiamata (la scelta forzata con grammatica era già stata scartata, gate C 33/74), oppure accettare.
  Aperto come limitazione.

## MCP, 16 dicembre 2026 (seconda parte)

- `mcp.tools` dichiara gli strumenti omessi («N tools did not match the query», «N more matching tools not shown», «more arguments»)
  e li elenca in ordine deterministico.
- La card di approvazione ha un testo per strumento (`TOOL_TEXT`); gli strumenti sconosciuti ricevono una riga neutra. Verifica host.
- Telefono: l'elenco del server di prova ha nominato 3 strumenti su 3; il server è stato disabilitato dopo la prova.
- Link Markdown: l'etichetta diventa il testo del link (verifica host); gli URL nudi non vengono collegati. Telefono: etichetta visibile,
  destinazione non ispezionata.

## Limiti

Knowledge base lessicale BM25 con stemming leggero, non semantica/embeddings. MCP solo HTTP(S): niente stdio, OAuth, sampling, elicitation, sessioni SSE persistenti o subscriptions; il server MCP integrato espone tools/resources/prompts stateless e solo tool ALLOW non vincolati. La memoria di progetto è testo
del progetto: non concede permessi e il modello può sbagliare cosa annotare. Qualità del modello: errori di battitura
e ragionamenti lunghi con effort alto restano; la ricerca su un telefono caldo (stato termico 3) è lenta.
Esiti conservati nelle evidenze locali, separati per round, export e prompt cache.

## Server integrato (Built-in tools)

Un server MCP senza socket dentro l'app, con id fisso `builtin` e nome «Built-in tools». Passa dagli stessi punti del
registro dei server esterni: `mcp.tools` (ricerca), `mcp.call` (chiamata), approvazione ASK, limite del risultato,
risultato marcato come dato non attendibile, stato disabilitato e timeout/cache del registro. Non è il server MCP che il
nodo espone ai client (`McpServer.kt`), e non è raggiungibile dalla rete.

- Strumenti (`BuiltinToolSet.kt`, registro in `BuiltinTools.kt`): `calc` (aritmetica esatta con parser ricorsivo su
  BigDecimal, senza eval; limiti: 500 caratteri, profondità 64, esponenti tra -1000 e 1000, risultati tra 10^±1000),
  `utc_time` (orologio iniettato), `word_count` (testo fino a 100000 caratteri; nei fatti `mcp.call` accetta al massimo
  16384 caratteri di argomenti, quindi il limite pratico per il modello è più basso), `device_status` (batteria e spazio
  libero dell'area dati dell'app tramite `DeviceStatusSource`; nessun permesso runtime).
- Corsia: le chiamate al server integrato usano la corsia LOCAL; le altre chiamate `mcp.call` restano in NETWORK.
- Prompt (17 dicembre 2026): con `mcp.call` il blocco nomina solo gli strumenti attivi, con un esempio di chiamata costruito dal primo strumento attivo (nomi reali degli argomenti, valori segnaposto) e i casi che richiedono uno strumento: aritmetica → `calc`, ora UTC → `utc_time`, conteggi di parole, righe o caratteri → `word_count`, batteria o spazio → `device_status`. `utc_time` dichiara solo UTC: per altri fusi il modello usa l'ora UTC della nota di turno. Con `mcp.tools` e `mcp.call` e server esterni attivi, la riga «External MCP servers» elenca fino a cinque nomi (puliti, troncati a 40 caratteri, come dato non attendibile) e poi quanti restano. La nota di turno riporta anche offset e ora UTC, così una domanda sull'ora UTC non richiede uno strumento.
- Controllo del master: il server è attivo per impostazione predefinita, si può disattivare e disabilitare singoli strumenti
  da Amministrazione > MCP; non si può rimuovere né ricevere token o URL. Impostazioni in `builtin.json`.
- Permessi: gli strumenti non concedono permessi a nulla. `mcp.call` resta ASK e riservato al master, come per ogni server.
- Ricerca: la ricerca usa il nome e la descrizione in inglese, quindi una query in italiano come «moltiplicazione» non
  trova `calc`; la query «multiply» sì.
- Ponti verso servizi Android, solo lettura, ciascuno con un interruttore del master (OFF di default) in
  Amministrazione > MCP > Built-in tools (`BuiltinService.kt`, `BuiltinServiceSwitches.kt`):
  - `calendar_events` (`CalendarBridge.kt`): eventi nei prossimi 1–14 giorni (default 7), al massimo 20; titolo, inizio, fine, luogo; `READ_CALENDAR`.
  - `contacts_search` (`ContactsBridge.kt`): ricerca per nome, al massimo 10 contatti con fino a 3 numeri e 3 email; `READ_CONTACTS`.
  - `location_last_known` (`LocationBridge.kt`): ultima posizione memorizzata, coordinate arrotondate a 2 decimali, precisione ed età; `ACCESS_COARSE_LOCATION`. Nessun tracciamento, nessuna richiesta di fix nuovo, nessuna rete né geocodifica.
  - `network_status` (`NetworkBridge.kt`): Wi-Fi o dati mobili, a consumo, internet verificato; `ACCESS_NETWORK_STATE` (permesso normale, nessun popup).
- Permessi: accendere un interruttore chiede il permesso Android (`MainActivity`, `requestPermissions`); senza concessione resta OFF con il messaggio «Android did not grant the permission». Un permesso revocato dopo lascia l'interruttore ON e lo strumento risponde «Android permission not granted.» senza leggere nulla. Le fonti Android (`AndroidServicePermissions.kt`, `AndroidCalendarSource.kt`, `AndroidContactsSource.kt`, `AndroidLocationSource.kt`, `AndroidNetworkSource.kt`) rifiutano la lettura senza permesso.
- Interruttore OFF: lo strumento non compare in `mcp.tools` (nemmeno il nome) e non aggiunge token al prompt; una `mcp.call` diretta restituisce il testo «… access is off. The owner can turn it on in Administration > MCP > Built-in tools.» senza leggere nulla.
- Stato in `builtin.json` (chiave `services`); l'API master è `PUT /api/admin/mcp/builtin/services/{calendar|contacts|location|network}` con `{"enabled": bool}`: 202 quando attende il permesso del telefono, 404 per un servizio sconosciuto, solo master.
- Verifiche host: `BuiltinBridgeChecks`, `BuiltinServiceSwitchChecks`, `BuiltinServiceRouteChecks`, più `BuiltinCalcChecks`, `BuiltinToolsChecks`, `BuiltinRegistryChecks` (in `tools/kotlin-checks.txt`) e `tools/mcp_admin_ui_checks.mjs`. Le classi Android sono solo compilate dal progetto Gradle: non sono eseguite sul telefono e i permessi sul dispositivo non sono verificati. `AndroidDeviceStatus.kt` vale lo stesso.

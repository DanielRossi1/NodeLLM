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
| MCP | client Streamable HTTP, server del master, token nel Keystore; resources/prompts in lettura | PASS (+ loopback) | PASS (DeepWiki) |
| image search | `web.images` Openverse senza chiave, URL pubblici validati | PASS host (fake provider) | PASS probe in-app (rete reale, approvazione master) |
| run skill | `skills.run`: attiva una guida elencata per il task corrente, stesso budget di `skills.read` | PASS host | PASS probe in-app |
| grafici/schemi | tool `chart.create`/`diagram.create` validati dal broker; fallback blocchi ```chart/```diagram | PASS renderer/host | PASS in-app: ChatTask ha chiamato `chart.create`; qualità residua aperta su altri casi |
| memoria Work | `AGENTS.md` e file d'istruzioni nel contesto; regole in harness di sistema | PASS | PASS |
| salva/condividi | Save image / Share sotto grafici e schemi, Save file / Share per HTML | PASS | PNG barre V11 write/reopen/receiver PASS; altri formati da estendere |

## Salvataggio e condivisione (richiesta del 17 ottobre)

In chat grafici e schemi restano SVG interattivi; il PNG (titolo, unità, grafico, legenda, scala 2×, al massimo
4096 px) si genera solo premendo Save image o Share (`web/message-export.js`). Telefono: Save apre il selettore
documenti di sistema (nessun permesso di archiviazione), Share una copia privata in `cache/shared/<uuid>/` servita
in sola lettura da `SharedFileProvider` all'app scelta, per un'ora. Browser LAN: download, o condivisione del browser
se accetta file. Tipi ammessi: PNG (firma verificata), SVG, HTML, CSV, testo; ≤ 8 MiB; nome ripulito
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

## Limiti

Knowledge base lessicale BM25 con stemming leggero, non semantica/embeddings. MCP solo HTTP(S): niente stdio, OAuth, sampling, elicitation, sessioni SSE persistenti o subscriptions; il server MCP integrato espone tools/resources/prompts stateless e solo tool ALLOW non vincolati. La memoria di progetto è testo
del progetto: non concede permessi e il modello può sbagliare cosa annotare. Qualità del modello: errori di battitura
e ragionamenti lunghi con effort alto restano; la ricerca su un telefono caldo (stato termico 3) è lenta.
Esiti conservati nelle evidenze locali, separati per round, export e prompt cache.

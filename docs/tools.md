# Strumenti del nodo

Aggiornamento 13 ottobre 2026. Stato e prove: [verification](verification.md).

## Uso

Chat → +: slider Thinking effort e Approvazioni, poi Ricerca web, Deep research,
Code execution, Immagini, MCP. Si invia sempre un'istruzione al modello; gli
strumenti selezionati diventano capacità che il modello può chiamare. Serve un
template strumenti verificato. Gli esecutori mancanti restano disabilitati.

Approvazioni personali, persistenti per utente:

| Livello | Comportamento |
| --- | --- |
| Chiedi | Conferma ogni chiamata, anche se il master ha configurato Consenti |
| Auto lettura | Automatizza solo web.search; il codice richiede conferma |
| Auto consentito | Per il master nativo, pre-approva le chiamate che la policy chiede di confermare (Chiedi), con le eccezioni elencate sotto |

Eccezioni di Auto consentito:

- Le URL non ancora mostrate nella conversazione (`web.fetch`, apertura pagina)
  restano da confermare in ogni modalità.
- Le chiamate MCP che usano fotocamera o microfono tramite gli strumenti
  integrati (`camera_capture`, `microphone_transcribe`, `microphone_level`,
  invocati con `mcp.call` sul server `builtin`) restano in attesa di conferma,
  a meno che il master non abbia contrassegnato quello strumento con "Esegui
  senza chiedere" nelle impostazioni MCP.
- Il contrassegno non supera Nega, né le scelte esplicite del composer Chiedi
  e Auto lettura, che chiedono sempre conferma.

Gli altri strumenti MCP, inclusi quelli dei server esterni e `sensors_read`,
seguono la modalità del composer come ogni altro strumento.

Solo il master nativo può preapprovare i propri strumenti con policy Chiedi.
I client continuano ad attendere il master per Chiedi; Nega non viene mai
superato. I consensi sono vincolati agli argomenti immutabili e alla versione
policy, con scadenza. Il modello non concede permessi a se stesso.

Amministrazione → Configurazione → Strumenti: policy Nega/Chiedi/Consenti,
chiave Brave Search e approvazioni dei client con argomenti completi. La chiave
è cifrata con Android Keystore, mai restituita alla pagina. Nessuna ricerca
reale senza una chiave configurata; nessuna quota acquistata automaticamente.

Le skills sono risorse testuali del master, disponibili nel contesto di tutte
le richieste, indipendentemente dai toggle chat. Amministrazione → Configurazione
→ Skills gestisce nome, provenienza, testo, abilitazione e SHA-256. Massimo 16
risorse, 1536 caratteri complessivi abilitati per contenere il consumo di contesto.
Le skills non concedono permessi al broker né eseguono codice autonomamente.

I risultati web includono URL e snippet e rientrano nel transcript tipizzato,
prima del successivo turno del modello nella coda AI. Sono contenuti esterni
non fidati. Nessun fetch automatico delle pagine dei risultati.

## API autenticate

Le chiavi con `inference:submit` sono idonee agli strumenti, sempre soggette alla
policy master. Il broker deriva internamente lo scope tool; nessun payload può
assegnare scope, proprietario, privilegi o un’approvazione.

| Endpoint | Comportamento |
| --- | --- |
| `GET /api/tools` | Disponibilità e policy effettiva per ciascuno strumento |
| `POST /api/tools/runs` | Ammissione; `{tool, arguments}` |
| `GET /api/tools/runs/{id}` | Solo proprietario; stato/output/fonti/metadati |
| `DELETE /api/tools/runs/{id}` | Annullamento da proprietario |
| `GET /api/admin/tool-approvals` | Solo bridge nativo master; richieste in attesa |
| `POST /api/admin/tool-approvals/{id}` | Solo nativo; `{allow:true/false}`, una volta |

Argomenti ammessi: `code.run` con `{language:"lua", code:"print(42)"}` (oppure
`path` di un file Work, il linguaggio è scelto dall'estensione); `code.execute` e
`python.execute` restano come nomi precedenti fissi a JavaScript e Python. Anche
`web.search` con `{query:"testo da cercare"}`. JSON rigoroso, corpo massimo 64 KiB.
Codice 32 KiB, query 600 caratteri. Errori: 400 schema, 403 policy/gestione remota,
429 ammissione, 503 esecutore/provider assente. Errori di esecuzione nel run.

Stati: WAITING_APPROVAL, QUEUED, RUNNING, COMPLETED, FAILED, CANCELLED.
Approvazione vincolata a identità, client, ID run, digest argomenti e versione
policy. Attesa massima 5 minuti; approvazione consumabile una sola volta.
Revoca controllata prima di avvio, durante polling sandbox e prima di consegnare
risultati. Una richiesta di rete già inviata non può essere ritirata dal provider.

Lane strumenti seriale: massimo 16 run non terminali, 4 per client, 64 record
in memoria; i terminali più vecchi sono eliminati per nuove ammissioni. Nessuna
persistenza/recovery dei run. Attese rete e approvazioni non occupano lo slot AI.
Le run del telefono sono eseguite prima di quelle dei client (FIFO fra loro) e non
contano nel tetto condiviso di 16; restano il limite di 4 per identità e la
non-preemption della run in corso. I livelli Bassa/Normale/Alta non si applicano alla lane strumenti.

## Sandbox verificabile

QuickJS ufficiale 2026-06-04, MIT; archivio fissato in `tools/fetch-quickjs.py`.
Libreria JNI distinta dal motore LLM, in un servizio Android `isolatedProcess`
non esportato. L’applicazione inizializza il nodo soltanto nel processo che lo usa.

JavaScript sincrono, `print` e `console.log`; nessun modulo std/os, filesystem,
rete, processo, ambiente o JNI esposto al codice. Atomics e SharedArrayBuffer
rimossi per evitare attese bloccanti. Promise/event loop, Python, shell e altri
linguaggi non fanno parte di questo runtime verificato.

Limiti: heap QuickJS 16 MiB (non tutta la RAM del processo Android), stack runtime
512 KiB, interrupt dell’interprete dopo 2 s, timeout esterno 7 s con unbind del
servizio e terminazione del processo isolato. stdout 16 KiB, diagnostica fino
a 1024 byte aggiuntivi. Risposta controllata prima di esporla nel broker.

La UI master richiede una conferma per policy Chiedi. Browser/client esterni
attendono la decisione in Amministrazione → Configurazione → Strumenti; non possono approvare.

## Ricerca: implementazione e limiti

Brave Search HTTPS, host/endpoint del provider fissati nell’adapter, TLS di sistema,
redirect negati, query codificata, cinque risultati, risposta massima 512 KiB,
timeout connessione 4 s e lettura 5 s con budget lettura 10 s. La chiave resta
nel backend e non è restituita alle UI/API. Il master può rimuoverla sul telefono.

Parser e gestione provider assente sono testati. Una ricerca reale con chiave,
quota/provider e rete del telefono richiede configurazione e prova dedicata.
Immagini (`web.images` Openverse), deep research come workflow espanso dal server e MCP (client verso server esterni e server integrato stateless su `/mcp` con tools/resources/prompts) hanno esecutori reali; `skills.run` attiva una guida elencata nel run corrente. Restano fuori stdio/OAuth/sampling/elicitation MCP, video/generazione media e terminale/shell senza root.

Fonti: [QuickJS API](https://bellard.org/quickjs/quickjs.html),
[servizi Android isolati](https://developer.android.com/guide/topics/manifest/service-element),
[Brave Search API](https://api-dashboard.search.brave.com/app/documentation/web-search).


## Linguaggi della sandbox

Registro unico in `gateway/.../SandboxLanguages.kt`; il modello riceve solo i
linguaggi compilati e attivi dal master. Ogni linguaggio ha runtime nativo separato,
stessi limiti (2 s, heap 16 MiB, output 16 KiB per flusso, sorgente 32 KiB) e nessun
accesso a file, rete o processi.

| Id (alias) | Runtime | Estensioni | Stato |
| --- | --- | --- | --- |
| `javascript` (`js`, `quickjs`) | QuickJS 2026-06-04 | .js | compilato; verifiche precedenti nel registro di verifica non distribuito |
| `python` (`py`, `micropython`) | MicroPython 1.29.0 | .py | compilato; target come in `micropython.md`; moduli: math, cmath, json, re, collections, random, struct, binascii, heapq, io.StringIO |
| `lua` | Lua 5.4.9 | .lua | compilato per arm64 (`libnodellm_lua.so`); prova sul telefono da eseguire |
| `sql` (`sqlite`) | SQLite 3.54.1 | .sql | compilato per arm64 (`libnodellm_sqlite.so`); prova sul telefono da eseguire |

Lua: librerie base (senza `require`, `dofile`, `loadfile`), `string`, `table`,
`math`, `utf8`, `coroutine`, `os.time/clock/date`, `io.read/io.write`. SQL: ogni
esecuzione apre un database `:memory:` vuoto; le istruzioni sono separate da `;`
e ogni result set stampa l'intestazione e le righe come `a | b`. Se una prova sul
telefono fallisce, il linguaggio torna `compiled = false` e non è più offerto.

## Python aggiunta il 14 ottobre

`python.execute` esegue MicroPython core in UID isolato, con default ASK; il
modello riceve schemi JS/Python dal toggle unico Codice secondo policy.
Host, target e ciclo dalla UI PASS in `build/micropython-target/`.
Limiti e riproduzione in [micropython.md](micropython.md), senza Python completo
o librerie desktop. Il JavaScript preesistente conserva API e cancellazione.

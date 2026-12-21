# API testuali

Il gateway Android espone HTTPS con certificato locale. Verificare l'impronta
SHA-256 mostrata sul telefono e configurare la fiducia nel certificato prima
di collegare un client. Le chiavi utente non concedono accesso master.
La porta Android è stabile: default configurabile 8080, modificabile dal telefono
per il prossimo riavvio. Un conflitto di bind è un errore, senza fallback casuale.
Gli indirizzi IP dipendono dalla rete.

## Chat completions

`POST /v1/chat/completions` implementa un sottoinsieme testuale del formato
Chat Completions. Il contratto è verificato dai test del gateway; le evidenze
Android sono riportate in [verification](verification.md).

Servono `Authorization: Bearer …` (in alternativa `x-api-key: …`, usato dagli SDK della Messages API;
se presenti entrambi vale Authorization), `Content-Type: application/json` e tutti
gli scope `inference:submit`, `jobs:read`, `jobs:cancel`.

| Campo | Supporto e limiti |
| --- | --- |
| `model` | Obbligatorio; ID presente in `GET /v1/models` |
| `messages` | Messaggi `system`/`developer` iniziali facoltativi, poi 1–64 messaggi `user`/`assistant`; contenuto stringa non vuota oppure 1–64 parti `{type:"text",text:"…"}`, unite con newline; ultimo messaggio `user` |
| `stream` | Booleano, predefinito `false` |
| `stream_options` | Solo con `stream: true`: `{include_usage: bool}`; con `true` l'ultimo chunk prima di `[DONE]` ha `choices: []` e `usage` |
| `stop` | Stringa o fino a 4 stringhe (1–128 caratteri). Gestite dal gateway anche a cavallo dei chunk: il testo si ferma prima della sequenza, la generazione viene annullata, `finish_reason: "stop"`, `usage` dal runtime |
| `temperature` | 0–2; 0 seleziona greedy |
| `top_p` | Maggiore di 0 e al massimo 1, rappresentabile in float32 |
| `max_completion_tokens` oppure `max_tokens` | Intero 1–2048; usare un solo campo |
| `top_k` | Estensione locale: intero 0–10000; 0 disabilita il filtro |
| `min_p` | Estensione locale: 0–1; 0 disabilita il filtro |
| `repeat_penalty` | Estensione locale: 0.1–2; 1 disabilita la penalità |
| `repeat_last_n` | Estensione locale: intero 0–8192; 0 disabilita la finestra |
| `seed` | Estensione locale: intero 0–4294967294 o null per seed casuale |
| `n` | Assente oppure 1 |
| `user` | Stringa fino a 256 caratteri, ignorata; non cambia identità o permessi |
| `presence_penalty`, `frequency_penalty` | Numeri da -2 a 2 (compatibili con lo standard chat-completions), predefinito 0 = nessun effetto; si sommano a `repeat_penalty` |
| `dry_multiplier` | Estensione locale: 0–5; predefinito 0 disattiva il campionatore DRY (penalità per sequenze ripetute) |
| `dry_base` | Estensione locale: 1–4; predefinito 1.75; usato solo con DRY attivo |
| `dry_allowed_length` | Estensione locale: intero 1–20; predefinito 2; lunghezza di sequenza tollerata prima della penalità |
| `dry_penalty_last_n` | Estensione locale: intero -1–1048576; -1 (predefinito) usa tutta la finestra di contesto, 0 disattiva la penalità |
| `dry_sequence_breakers` | Estensione locale: da 0 a 8 stringhe, ciascuna da 1 a 16 caratteri senza NUL; predefinito `["\n", ":", "\"", "*"]` |
| Valori non numerici, `NaN`, infiniti o fuori intervallo | Rifiutati con 400 `INVALID_REQUEST`; nessun valore viene corretto in silenzio |
| `logprobs` | Solo booleano `false` |
| `response_format` | `text` (predefinito), `json_object` o `json_schema`: vedi [Output strutturato](#output-strutturato) |

Campi non presenti nell'elenco (per esempio `tools`, `tool_choice`, `parallel_tool_calls`)
sono rifiutati con 400. `/v1/completions` e `/v1/embeddings` non sono disponibili in questa versione.

I parametri omessi ereditano il preset del modello caricato. Nei nuovi preset
Automatic, contesto/output sono calcolati dalla RAM: [automatic-limits.md](automatic-limits.md).
Il vecchio fallback manuale usa massimo output512, temperatura0.7, top_p0.9, top_k0,
min_p 0, repeat penalty 1, finestra 64 e seed casuale. Il massimo implicito è
ridotto al budget per richiesta della chiave; un massimo esplicito oltre quota
non viene ridotto silenziosamente. Contesto, thread e prompt rimangono master.
Le estensioni locali non costituiscono una promessa di compatibilità degli SDK.
La penalità di ripetizione considera i token generati nella finestra, senza
penalizzare il prompt; top_k/min_p sono filtri del sampling stocastico.

Massimo 64 KiB di JSON UTF-8 e 32 000 unità UTF-16 complessive nei contenuti.
Il contesto effettivo deve inoltre rientrare nel limite del modello caricato.
Il system prompt è configurato dal master sul telefono e aggiunto dal runtime.
I messaggi `system`/`developer` del client sono ammessi solo in testa: vengono uniti
come istruzioni del client e inseriti nell'ultimo turno utente, sotto il system prompt
del master e le skills. Non concedono permessi né scope; il rispetto semantico da parte
del modello non è garantito. Un `system` dopo il primo messaggio utente → 400. Limite
cumulativo invariato (32000 caratteri) e stesso comportamento su `/api/jobs`.
Campi non elencati, ruolo `tool`, parti diverse dal testo, immagini, video e
tool call vengono rifiutati con 400. Array e oggetti non valgono come stringa
`type`, anche se contengono soltanto "text".
Non è dichiarata compatibilità completa con gli SDK Chat Completions.

Esempio con curl, dopo aver impostato `NODE_URL`, `NODE_KEY`, `NODE_CERT` e
`MODEL_ID` con i valori del proprio nodo. `NODE_CERT` deve essere un certificato
di cui sia stata verificata l'impronta:

```bash
curl --cacert "$NODE_CERT" "$NODE_URL/v1/models" \
  -H "Authorization: Bearer $NODE_KEY"

curl --cacert "$NODE_CERT" "$NODE_URL/v1/chat/completions" \
  -H "Authorization: Bearer $NODE_KEY" -H 'Content-Type: application/json' \
  --data "{\"model\":\"$MODEL_ID\",\"messages\":[{\"role\":\"user\",\"content\":\"Ciao\"}],\"temperature\":0,\"max_completion_tokens\":64}"
```

La risposta JSON contiene `id`, `object: "chat.completion"`, `created`, `model`
e una scelta con `message.role: "assistant"`, `message.content` e
`finish_reason: "stop"` oppure `"length"`. `usage` riporta i contatori del
runtime quando disponibili: token del prompt dopo il template e il system
prompt, token generati di contenuto e somma. Il token di fine sequenza non
emesso nel testo non è incluso nei token di completamento. Nessuna stima basata
sui caratteri viene presentata come conteggio del tokenizer.

Per SSE aggiungere `"stream":true` al JSON e `--no-buffer` a curl. La risposta
è `text/event-stream`: primo evento con `delta.role`, eventi con `delta.content`,
evento finale con `delta: {}` e `finish_reason`, quindi `data: [DONE]`.
Gli eventi intermedi hanno `finish_reason: null`; i commenti `: keep-alive`
possono comparire mentre si attende. Non sono emessi eventi di usage in streaming.
Un errore dopo l'apertura dello stream è un evento JSON con `error`, seguito
da `[DONE]`; il client deve controllarlo prima di leggere `choices`.

## Coda, durata e annullamento

Chat locale, `/api/jobs`, chat completions, token, immagini e audio (trascrizione) condividono un unico worker di
inferenza e un'unica coda di priorità. Le priorità server degli endpoint sono `chat`, `chat.completions`,
`tokens`, `images`, `audio.transcriptions` e `audio.speech` (riservato al TTS neurale, non ancora usato); i client non possono scegliere una priorità nel JSON.
Sono ammesse al massimo due connessioni chat completions simultanee per gateway,
comprese quelle in attesa in coda. Un ulteriore tentativo riceve 429 senza
accodare un lavoro. Il pool HTTP dispone di otto worker: il limite completion
lascia capacità per gli endpoint di controllo nelle condizioni di uso ordinarie.

La durata massima di una completion è 120 secondi, inclusa l'attesa in coda.
Alla scadenza viene richiesto l'annullamento.

Lo slot di una completion in streaming si libera alla fine della generazione. Uno stream
senza lettore per 30 secondi (`streamIdleMillis`, predefinito 30000) viene chiuso e il lavoro
annullato; un lettore fermo più a lungo, anche con un socket lento, perde il lavoro. La
disconnessione durante una risposta JSON non è rilevata subito: il lavoro termina o viene
annullato alla scadenza.

Limite di frequenza per chiave: la chiave è il segreto bearer (o `x-api-key`), non l'indirizzo IP.
Ogni budget è un secchio di token separato: parte pieno, non supera la capacità indicata e recupera
token in modo continuo. Una richiesta accettata consuma un token; una richiesta respinta non ne consuma.

| Budget | Richieste coperte | Capacità (burst) | Recupero |
| --- | --- | --- | --- |
| generazione | tutte le richieste non elencate sotto, anche `GET /v1/models` | 60 | 60 al minuto (1 al secondo) |
| poll di stato | `GET /api/jobs/{id}`, `GET /api/conversations/runs/{id}`, `GET /api/admissions/{id}` | 600 | 600 al minuto (10 al secondo) |
| trasferimento allegati | `PUT /api/attachments/{id}/content/{n}`, `GET /api/attachments/{id}`, `POST /api/attachments/{id}/complete` | 400 | 1200 al minuto (20 al secondo) |

Oltre il limite la risposta è HTTP 429 con codice `RATE_LIMITED` e l'header `Retry-After`, un intero
di almeno 1 secondo dopo cui riprovare. Le altre 429 (coda piena, connessioni di completion, budget
token) non includono `Retry-After`. Il limite è fisso nel nodo e non è configurabile dal telefono.
Il master non usa HTTP e non è soggetto al limite. Il registro conserva al massimo 4096 chiavi; una
chiave esclusa dal registro riparte con il secchio pieno.

Il corpo JSON deve avere al massimo 64 livelli di annidamento; oltre, 400 `JSON_TOO_DEEP`.
Un corpo non valido riceve 400 `INVALID_REQUEST` con un messaggio che nomina il campo e il valore atteso,
per esempio `"n" must be 1` o `"stream" must be true or false.`; il formato dell'errore non cambia.
Il parser HTTP accetta solo JSON standard.
Una disconnessione durante l'attesa di una risposta JSON non è rilevata
immediatamente: il lavoro termina oppure viene annullato al timeout.
Il worker conserva lo slot fino all'uscita del backend, anche dopo cancellazione.

La UI dei client usa il protocollo lavori con polling, pulsante **Ferma** e
cancellazione nella pagina Attività. L'app sul telefono riceve invece i token in
push sul canale nativo (`WebMessagePort`, vedi sotto); lo streaming di rete per i
servizi esterni resta SSE su HTTPS. Se il polling fallisce, la UI tenta di annullare il
lavoro e segnala quando l'annullamento non è confermato.

## Altri endpoint

| Endpoint | Comportamento |
| --- | --- |
| `GET /api/session` | Identità e scope; master remoto sempre assente |
| `GET /api/capabilities` | Runtime, modelli e capacità effettive |
| `GET /v1/models` | Modelli attualmente caricati |
| `POST /api/jobs` | Ammissione asincrona, 202 con ID lavoro |
| `GET /api/jobs` | Lavori visibili alla propria identità: solo `id`, `endpoint`, `state`, `submittedAt` |
| `GET /api/jobs/{id}` | Stato, testo progressivo, errore ed esito del runtime |
| `DELETE /api/jobs/{id}` | Annullamento del proprio lavoro |

`POST /api/jobs` accetta `prompt` oppure `messages`, `model` opzionale e
`parameters` con `maximumTokens`, `temperature`, `topP`, `topK`, `minP`,
`repeatPenalty`, `repeatLastN`, `seed`, `presencePenalty`, `frequencyPenalty`, `dryMultiplier`, `dryBase`,
`dryAllowedLength`, `dryPenaltyLastN`, `sequenceBreakers` (stessi intervalli, nomi in camelCase), `thinkingEffort` (`auto/low/medium/high`).
Valori e default seguono la tabella precedente. Gli stessi limiti
testuali si applicano. I lavori non persistono al riavvio; la cronologia delle chat usa storage separato e persistente.

Gli errori includono `code`, `message` e un oggetto `error` con `code`,
`message`, `type`. Codici HTTP principali: 400 input/modello non valido,
401 credenziale, 403 scope/origine/host, 405 metodo, 413/415 dimensione/tipo,
429 coda, connessioni o budget token, 502 generazione interrotta, 503 runtime senza modello.
Gli endpoint `/api/admin…` rispondono 403: le impostazioni sono solo native.

## Audio: trascrizione e turno vocale

Richiedono lo scope `inference:submit`, usano la stessa autenticazione, il budget per chiave (categoria «generazione»), i limiti di
coda e il formato di errore degli altri endpoint `/v1`. Ogni trascrizione è un lavoro nella coda globale (endpoint
`audio.transcriptions`): il master ha priorità assoluta, i client seguono priorità di endpoint e di chiave. Il modello STT è scelto dal
master; senza modello installato la risposta è 503 `SPEECH_UNAVAILABLE` («No speech-to-text model is installed»).

`POST /v1/audio/transcriptions` (multipart/form-data, corpo massimo 16 MiB, durata massima 600 s):

| Campo | Note |
| --- | --- |
| `file` | Obbligatorio. Solo WAV (RIFF): PCM 16 bit, PCM 24 bit o float 32 bit, 1-8 canali (mediati a mono), 8-192 kHz. Altri contenitori (MP3, M4A, Ogg, FLAC, WebM): 415 `UNSUPPORTED_AUDIO_FORMAT` con l'elenco dei formati supportati. Audio vuoto o troppo lungo: 400 `INVALID_AUDIO` |
| `model` | Opzionale: `whisper-1` (alias) o l'ID del modello configurato; altro: 400 `MODEL_UNAVAILABLE` |
| `language` | Opzionale: codice di due o tre lettere o `auto` (rilevamento). Se è omesso o vuoto si usa la lingua di parlato del proprio profilo (Profilo > Personalizzazione, "Speech language": it, en, fr, de, es, pt); senza preferenza, o per Automatic, il motore rileva la lingua. Un valore esplicito, incluso `auto`, è usato così com'è. Con un modello solo inglese la lingua è ignorata (come negli altri percorsi di trascrizione) e il valore resta validato. Il default riguarda solo le chiamate con la propria chiave o sessione; non cambia altri endpoint.
| `response_format` | `json` (default, `{"text"}`), `text` (text/plain), `verbose_json` (`task`, `language` come codice, `duration` in secondi, `text`, `segments` sempre vuoto: nessun timestamp). `srt`/`vtt`: 400 |

Altri campi sono rifiutati con 400 (nessuna opzione viene ignorata in silenzio). La risposta arriva a trascrizione conclusa; oltre 300 s di
attesa in coda il lavoro è annullato (503 `TRANSCRIPTION_TIMEOUT`). Coda piena: 429 `QUEUE_FULL`.

`POST /v1/audio/speech` è la sintesi vocale, nella forma dell'API audio comune. JSON con `input` (obbligatorio, al massimo 4000 caratteri), `model` (opzionale: `tts-1`,
`tts-1-hd` o il nome del modello voce; il nodo ha un solo modello voce), `voice` (opzionale: nome F1-F5 / M1-M5 o numero; assente o `default` = voce scelta dal master;
altri nomi: 400), `response_format` (`wav` default, `pcm` = PCM16 mono little-endian; altri: 400 `UNSUPPORTED_RESPONSE_FORMAT`), `speed` (0,8-1,3), `language` (opzionale,
codice supportato dal modello; assente = lingua di parlato del profilo se il modello la parla, altrimenti il default del pacchetto, `it`), `normalize` (booleano, default `false`: il testo è letto così com'è; `true` toglie il markdown e scrive in parole numeri, date, ore, valute e unità per italiano e inglese). Altri campi: 400. Scope
`inference:submit`, stesso budget per chiave di `/v1`; un lavoro nella coda globale (endpoint `audio.speech`), risposta a sintesi conclusa. Headers: `Content-Type`
(`audio/wav` o `audio/pcm`), `X-Synthetic-Audio: true` (l'audio è generato da una macchina e va dichiarato come tale), `X-Sample-Rate`, `X-Audio-Duration-Ms`. Errori: 503
`TTS_UNAVAILABLE` (nessun modello voce: «No voice model is installed. Download one in Models > Text to speech.», o motore non caricato), 429 `QUEUE_FULL`, 503
`SYNTHESIS_TIMEOUT` (300 s) / `SYNTHESIS_CANCELLED` / `SYNTHESIS_FAILED`. `GET /api/capabilities` espone `textToSpeech`. Dettagli e limiti: `docs/speech.md`.

`POST /api/voice/turn` è il turno vocale deterministico per la UI web: stessi campi `file` e `language`, più `request`, un oggetto JSON con
le opzioni del run di conversazione (`chat`, `project`, `tools`, `skills`, `model`, `parameters`, `previousRun`; `messages` è vietato: la
trascrizione è il messaggio utente). La risposta è SSE (`event:` + `data:` JSON), una sola connessione per turno, al massimo due turni attivi per utente:

| Evento | Dati |
| --- | --- |
| `start` | `id` del turno |
| `transcribing` | `stage: "stt"`, `state` della coda (`QUEUED`, `RUNNING`); si ripete al cambio di stato |
| `transcript` | `text`, `language`, `durationMs`, `processingMs` |
| `answering` | `stage: "llm"`, `run` (id del run di conversazione, leggibile con `/api/conversations/runs/{id}`) |
| `sentence` | `text` (una frase completa del testo visibile, già pulita per la voce), `index`, `language` e i campi di voce di `speak`; esce **durante** la generazione, in ordine, mai testo di ragionamento o markup di strumenti. Il client la legge subito. Non esce per una risposta arrivata intera (la legge `speak`) |
| `answer` | `text`, `run`: risposta completa |
| `speak` | `text`, `language`, `streamed` (true se sono già uscite frasi `sentence`: il client chiude soltanto lo stream, non rilegge il testo); con un modello voce attivo anche `audio: "node"`, `voice` (nome scelto dal master) e `speed`: il client richiede la sintesi con `POST /v1/audio/speech` (con la propria chiave e priorità, frase per frase) e riproduce il WAV; senza `audio` la legge con le voci di piattaforma |
| `done` | fine regolare |
| `failed` | `stage` (`stt` o `llm`), `code`, `message`; nessuno stadio successivo viene avviato |
| `cancelled` | `stage` |

Ordine garantito: lo STT è in coda al momento della richiesta; il run LLM è accodato solo dopo che lo STT è riuscito con una trascrizione non
vuota (silenzio: `failed`, `NO_SPEECH`); `speak` esce solo dopo il completamento del run; le `sentence` escono prima, mentre il run scrive. Annullamento: `DELETE /api/voice/turn/{id}`
(solo il proprietario) o chiusura della connessione. Dalla chat nativa del telefono (senza streaming HTTP) la rotta risponde 400 `STREAMING_REQUIRED`.

Il modello è quello STT attivo scelto dal master in Modelli (provider `ActiveSpeechModel`).
`GET /api/capabilities` espone `speechToText` (`available`, `reason`, `code`, `model`). `code` is stable: `NO_MODEL` (no speech model selected or its file is missing), `ENGINE_UNAVAILABLE` (the native engine or CPU cannot run it), `STARTING` (cold start: the model library is still being read, `available` false, retry shortly), null when available; match on `code`, not on the `reason` wording.


## Responses API

`POST /v1/responses` implementa il sottoinsieme testuale della Responses API sulla
stessa coda, priorità `chat.completions`, budget e limiti di connessione. Campi: `model`
obbligatorio; `input` stringa oppure elenco di messaggi `{role, content}` con ruoli
`user`/`assistant` e `system`/`developer` solo iniziali, contenuto stringa o parti `input_text`/
`output_text`; `instructions` (istruzioni del client, sotto il master); `max_output_tokens`,
`temperature`, `top_p`, `presence_penalty`, `frequency_penalty`, le estensioni DRY `dry_*` e `dry_sequence_breakers` (come sopra),
`stream`, `store`, `metadata`, `user`, `text.format` (`text`, `json_object` o `json_schema`: vedi [Output strutturato](#output-strutturato)).
Nulla viene conservato: `previous_response_id`, strumenti, immagini, file e `reasoning` → 400.
Risposta: `object: "response"`, `status` `completed` oppure `incomplete` con
`incomplete_details.reason = "max_output_tokens"`, un elemento `message` con `output_text`,
`usage.input_tokens/output_tokens/total_tokens`. Streaming SSE con `sequence_number` crescente:
`response.created`, `response.output_item.added`, `response.content_part.added`,
`response.output_text.delta`…, `response.output_text.done`, `response.content_part.done`,
`response.output_item.done`, `response.completed` (o `response.incomplete`); errori come `error`.

Gli elementi messaggio reinviati a Responses possono includere `id` stringa
fino a 256 caratteri e `status: "completed"`: sono echi ignorati, senza storage
o privilegi aggiuntivi. Stati incompleti restano rifiutati.

## Output strutturato

Disponibile su `POST /v1/chat/completions` (`response_format`) e su `POST /v1/responses` (`text.format`):

- `{"type":"text"}` (predefinito): nessun vincolo.
- `{"type":"json_object"}`: un oggetto JSON qualsiasi.
- `{"type":"json_schema","json_schema":{"name","schema","strict?","description?"}}` in chat; su Responses i campi
  `name`, `schema`, `strict?`, `description?` sono allo stesso livello di `type`. `name`: 1–64 caratteri `A–Z a–z 0–9 _ -`.

La grammatica garantisce la forma del JSON per costruzione: non ne garantisce la correttezza dei valori.
Nessuna parola chiave dello schema viene ignorata in silenzio; ciò che non è supportato è rifiutato.

Sottoinsieme ammesso:

- Tipi `object`, `array`, `string`, `number`, `integer`, `boolean`, `null`; `type` può essere un elenco (es. `["string","null"]`).
- `object`: `properties` (≤ 32), `required` (≤ 32, solo nomi di `properties`). `additionalProperties` assente o `false`:
  le chiavi extra non vengono mai generate. Le proprietà sono emesse nell'ordine dichiarato; quelle non `required` possono mancare.
- `array`: `items` obbligatorio; `minItems` e `maxItems` ≤ 32. Senza `maxItems` la lunghezza non è limitata.
- `string`: `minLength` e `maxLength` ≤ 256. Senza limiti la lunghezza non è limitata.
- `enum` e `const`: valori scalari, al massimo 64, ciascuno al massimo 256 caratteri; coerenti con `type` se presente.
- `anyOf`: da 1 a 4 rami. `oneOf`: solo con rami dal tipo singolo e distinto (integer e number si sovrappongono e sono rifiutati).
- `$ref`: solo `#/$defs/<nome>` locali, senza cicli; `$defs` solo alla radice.
- Annotazioni ignorate: `title`, `description`, `$comment`, `$schema`, `default`, `examples`.
  `strict` è accettato ma non cambia l'output: lo schema è sempre applicato.

Limiti: schema ≤ 16 KiB in forma compatta, profondità ≤ 8, ≤ 256 nodi, ≤ 1500 regole, grammatica generata ≤ 64 KiB.

Errori (HTTP 400, corpo `{"error":{"code","message"}}`):

| Codice | Caso |
| --- | --- |
| `UNSUPPORTED_SCHEMA_KEYWORD` | Parola chiave fuori dal sottoinsieme, per esempio `pattern`, `format`, `minimum`, `maximum`, `not`, `if`, `allOf`, `uniqueItems`, `patternProperties`. Il messaggio nomina la parola chiave |
| `UNSUPPORTED_SCHEMA` | Costrutto non supportato: `additionalProperties` diverso da `false`, `$ref` ricorsivo o non locale, `oneOf` con tipi sovrapposti, `items` mancante |
| `INVALID_SCHEMA` | Schema incoerente: `required` fuori da `properties`, `minLength` > `maxLength`, `$ref` a una definizione inesistente |
| `SCHEMA_TOO_LARGE`, `SCHEMA_TOO_DEEP` | Superati i limiti di dimensione, profondità o nodi |
| `UNSUPPORTED_RESPONSE_FORMAT`, `INVALID_RESPONSE_FORMAT` | Tipo di formato sconosciuto, campi non ammessi o `name` non valido |

Ragionamento: se il modello apre un blocco `<think>`, il vincolo si applica solo dopo la chiusura di quel blocco.
Il contenuto restituito è il JSON; il ragionamento segue le regole esistenti.

Terminazione: `finish_reason` non cambia. Se il limite di token scatta prima che il JSON sia completo,
`finish_reason` è `length` e il contenuto può essere un JSON incompleto: il client deve controllare `finish_reason`.

Non incluso in questa versione: `response_format` su `/api/jobs`, vincoli numerici (`minimum`, `maximum`, `multipleOf`),
`pattern` e formati, `allOf`/`not`, tool call strutturate. La validazione è host-only; non è ancora provata sul telefono.

## Messages API

I blocchi testuali possono includere `cache_control: {type:"ephemeral"}` con
`ttl` facoltativo "5m" o "1h". Il nodo valida e ignora questi suggerimenti:
non offre una cache al client e non cambia testo, modello o limiti.

`POST /v1/messages` accetta il sottoinsieme testuale del formato Messages e
usa la stessa coda, priorità dell'endpoint `chat.completions`, budget e limiti di connessione.
Campi: `model` e `max_tokens` obbligatori; `messages` con ruoli `user`/`assistant` e contenuto
stringa o blocchi `{type:"text", text}`; `system` stringa o blocchi di testo (diventa istruzione
del client, sotto quelle del master); `temperature`, `top_p`, `top_k`, `stop_sequences` (≤ 4),
`stream`, `metadata.user_id`. Immagini, documenti, tool e `thinking` → 400.
Risposta: `type: "message"`, `content: [{type:"text"}]`, `stop_reason` `end_turn`,
`max_tokens` o `stop_sequence` (con `stop_sequence`), `usage.input_tokens/output_tokens`.
Streaming SSE: `message_start`, `content_block_start`, `content_block_delta` (`text_delta`),
`content_block_stop`, `message_delta` (motivo e usage), `message_stop`; errori come
evento `error`. Gli errori HTTP usano il formato comune di NodeLLM (`error.type`, `error.message`).

Le tabelle precedenti delimitano il sottoinsieme implementato da NodeLLM; il conteggio dei token dei
messaggi è in `/v1/messages/count_tokens` (sezione Token);
non costituiscono una promessa di compatibilità completa con altri server o SDK.

## Token: tokenizzazione e conteggio

Gli endpoint token usano il tokenizer del modello caricato e passano dalla coda
globale, con la stessa priorità degli endpoint di chat: il master resta davanti a tutti
e il tokenizer non lavora mai in parallelo a una generazione. Richiedono la chiave con
scope `inference:submit`; senza scope rispondono 403 `SCOPE_REQUIRED`. Il limite di frequenza
per chiave si applica come agli altri endpoint non di polling.

| Endpoint | Richiesta | Risposta |
| --- | --- | --- |
| `POST /v1/tokenize` | `content` stringa **oppure** `messages`; `model` opzionale; `add_special` booleano (solo con `content`, default `true`) | `{tokens:[id…], count}` |
| `POST /v1/detokenize` | `tokens`: array di interi non negativi; `model` opzionale | `{content}` |
| `POST /v1/messages/count_tokens` | Sottoinsieme testuale di `/v1/messages`; `max_tokens` facoltativo | `{input_tokens}` |
| `POST /api/tokens/count` | Come `messages`/`parameters` di `/api/jobs`; `model` opzionale | `{count}` |

- Il `content` grezzo viene tokenizzato **senza** parsing dei token speciali: un marcatore di
  controllo scritto dal client resta testo. I marcatori definiti dal vocabolario sono comunque spezzati.
- `messages` (in `/v1/tokenize`) e i due endpoint di conteggio usano lo stesso template e la stessa
  segmentazione della generazione: il conteggio è quello del prompt che il modello riceverebbe, con
  istruzioni personali e skill applicate come per una richiesta di chat. La finestra rolling non viene applicata.
- `detokenize` rende i token di controllo come testo vuoto. Un id fuori dal vocabolario → 400.
- Limiti: `content` ≤ 256 KiB UTF-8; corpo ≤ 1 MiB per `/v1/tokenize` e `/v1/detokenize`;
  corpo ≤ 64 KiB per i conteggi (stessi parser della chat); risultati e array ≤ 32768 token (413 oltre).
- Attesa massima in coda 30 secondi: oltre, 503 e il lavoro scaduto non viene eseguito più tardi.
- Errori: 400 `INVALID_REQUEST`, 403 `SCOPE_REQUIRED`, 405, 413 `CONTENT_TOO_LARGE`/`TOO_MANY_TOKENS`/`BODY_TOO_LARGE`,
  415, 429 `QUEUE_FULL`, 501 `TOKENIZER_UNAVAILABLE` (runtime senza tokenizer), 503 `ENGINE_UNAVAILABLE` (nessun modello o coda non disponibile).

Stato di verifica: contratto e coda verificati su host con backend fittizio (`TokenChecks`, `TokenQueueChecks`);
la compilazione Android e la libreria nativa includono i nuovi JNI. Non verificato sul telefono con modello reale.

## Stato del nodo

`GET /api/status` è riservato al bridge nativo master: HTTP restituisce 403
anche con chiave valida. Le capacità pubbliche non includono diagnostica del nodo. Sul telefono
restituisce indirizzi HTTPS, stato del servizio, runtime e modello, memoria RAM
di sistema, RSS/picco del processo, spazio libero, batteria e stato termico.
`processCpuPercent` è il delta del tempo CPU aggregato del processo diviso per
la finestra `cpuWindowMs` e il numero `logicalCpus`; 100% indica tutti i core.
Le misure vengono memorizzate per un secondo e la UI le richiede ogni due.
Un valore negativo indica una misura non disponibile. Uptime e picco RAM si
riferiscono al processo, non a una singola richiesta. `queueBusy` non espone
identità né contenuti di altri utenti. Sul runtime host le metriche Android
non vengono simulate. Nessuna modifica è accettata da questa route; modello,
parametri del motore e server restano sul canale master nativo.

## Profilo e cronologia

- `GET /api/profile`, `PATCH /api/profile`: `displayName` (1–64 caratteri),
  `instructions` (massimo 4000), `thinkingEffort` (`auto`, `low`, `medium`, `high`),
  `historyEnabled` (booleano). Identità sempre derivata dall’autenticazione.
- `GET /api/chats`: elenco proprio, ordinato per aggiornamento e senza messaggi.
- `POST /api/chats`: `{title,messages}`; crea UUID sul server. Massimo 2000 chat e 6000 record totali (nessun tetto per le versioni di una chat, nessuna eliminazione automatica); oltre: 413 `HISTORY_LIMIT`.
- `GET/PUT/DELETE /api/chats/{id}`: lettura, aggiornamento e cancellazione propria.
- `DELETE /api/chats`: cancella tutte le chat proprie (run incluse); i progetti restano. `DELETE /api/projects`:
  cancella tutti i progetti propri (file inclusi); le chat restano. Entrambe rispondono `{deleted:true,count,preserved}`.
  Messaggi `{type: user|assistant|error,text,complete?}`; massimo 128 messaggi,
  titolo 120 caratteri, limite HTTP 64 KiB. Per storico lungo usare il protocollo
  paginato/incrementale descritto in [rolling-chat.md](rolling-chat.md).
  File privati con commit atomico e directory per identità; nessun ID filesystem
  è derivato dal titolo. Un ID di un altro utente restituisce 404.

Versioni: `POST /api/chats/{id}/fork` con `{expectedVersion,index,mode,text?}`
crea un nuovo ramo dal prefisso server; mode è edit (nuovo testo user) o
regenerate (nuova risposta dopo il user precedente). Indice zero-based,
chat paginata, testo edit 1..32000 caratteri e body entro 64 KiB. Versione
concorrente → 409; ownership propria, nessun ID run eseguibile nel prefisso.
`GET /api/chats/{id}/branches` elenca la famiglia. `PATCH/DELETE .../{id}/family`
archivia/ripristina (`{archived:boolean}`) o cancella tutte le versioni proprie;
le operazioni sul singolo id restano disponibili. Ogni ramo conta nel limite
100 e ha quota 2048 record/5 MiB. Dettagli in [chat-actions.md](chat-actions.md).

Il thinking effort personale viene applicato anche alle completion API. Il campo
`parameters.thinkingEffort` del lavoro asincrono può richiedere un livello diverso;
`auto` segue la preferenza personale. L’effort viene tradotto in una richiesta
qualitativa nel prompt, senza promessa di budget reasoning rigido o supporto
nativo di tutti i modelli. Le istruzioni personali affiancano il system prompt del
master, senza cambiare policy, scope o permessi. Le risposte incomplete salvate
vengono segnalate come interrotte alla riapertura; la UI non riprende automaticamente
un vecchio job. Il tema resta una preferenza del dispositivo.

## Gestione nativa client e coda

Le route `/api/admin/*` sono servite da `AdminRoutes` nel gateway e raggiungibili
solo da `Gateway.nativeDispatch`; HTTP restituisce 403 prima di qualunque effetto.
Il canale nativo è una `WebMessagePort` consegnata dall'app alla sola origine
`https://nodellm.local` dopo ogni caricamento; non esiste JavascriptInterface né
bearer master. Messaggi: `request` → `reply {status, body}`; `watch {job}` →
`delta {state, text}`… `end {state, error}`; eventi `event {name}`.

| Route nativa | Effetto |
| --- | --- |
| `GET /api/admin/node` | Modello, stato import, motore, porta, URL, impronta, livelli, regole strumenti; segreti solo come configurato/assente |
| `PUT /api/admin/engine` | `{contextSize 128–8192, threads 1–32}`, al prossimo caricamento |
| `PUT /api/admin/system-prompt` | `{systemPrompt ≤ 8000}`; 409 se la coda è occupata |
| `PUT /api/admin/port` | `{port 1024–65535}`, al prossimo riavvio del servizio |
| `PUT /api/admin/search-key` | `{secret}` scritto cifrato; vuoto rimuove |
| `POST /api/admin/model/pick` · `/model/reload` | Selettore file Android o ricarica; esito in `modelTask` |
| `PUT /api/admin/priorities/{chat\|chat.completions}` | `{level: LOW\|NORMAL\|HIGH}` |
| `PUT /api/admin/tool-policy/{tool}` | `{decision: DENY\|ASK\|ALLOW}` |
| `GET/POST /api/admin/clients`, `PATCH /api/admin/clients/{id}` | Elenco con `status`, creazione, modifica dei limiti |
| `DELETE /api/admin/clients/{id}` | Revoca: immediata e definitiva, il record resta nello storico (`revokedAt`) |
| `POST /api/admin/clients/{id}/suspend` · `/resume` | Sospende o riattiva; 409 su una chiave revocata |
| `POST /api/admin/clients/{id}/forget` | Elimina il record dallo storico; 404 se assente. Con `{"purgeData": true}` elimina anche i dati dell'utente, solo per chiavi revocate o scadute (409 `KEY_ACTIVE` altrimenti); 409 `USER_DATA_IN_USE` se un'altra chiave lo usa; 409 `USER_BUSY` se il lavoro dell'utente non si ferma in tempo, senza cancellazioni; 503 se la cancellazione non è disponibile. Predefinito: `false`, corpo vuoto accettato |
| `POST /api/admin/clients` con nome già usato | 409 `CLIENT_NAME_TAKEN`; con `attachToUser` (userId di quell'utente) la chiave si aggiunge allo stesso utente, altrimenti 400 `ATTACH_TARGET_INVALID` |
| `GET /api/admin/queue`, `DELETE /api/admin/queue/{id}` | Coda globale |

I corpi hanno campi esatti e tipi JSON stretti; campi in più → 400. La sessione
nativa ha ruolo MASTER, stessi scope chat del client e nessuna chiave trasferibile.
Nomi `master`, `native-master`, `phone-user` riservati, compresi i vecchi digest.

Ogni client ha creazione, scadenza (0 = nessuna), livello di priorità Bassa/Normale/
Alta (`LOW|NORMAL|HIGH`, pesi 25/50/75), massimo output 1–2048 token e budget
giornaliero output (giorno UTC). Fra i client il punteggio è livello endpoint +
livello chiave + aging (1 punto ogni 10 s, al massimo 50). Le richieste del telefono
formano una corsia separata: FIFO, sempre scelte prima di ogni client, fuori dai
limiti globali/per utente dei client con un tetto proprio di 8 in coda. Nessuna
preemption: un client già in generazione termina, poi parte il telefono (decisione
dell'utente del 13 ottobre). Valori 0–100 salvati in precedenza sono migrati al
livello più vicino (0 "Standard" → Normale, 5 "Batch" → Bassa, 30 "Interattivo" → Alta).
Il runtime può imporre un budget di contesto inferiore al massimo configurato.

I token output richiesti vengono prenotati prima dell’ammissione e restituiti se
la coda rifiuta o il job viene cancellato prima di partire. Al termine il consumo
è aggiornato dal contatore runtime. Una terminazione senza contatore verificabile
mantiene la prenotazione consumata. Le statistiche cumulative riportano richieste,
input e output; i contatori mancanti non sono inventati. Le prenotazioni rimaste al
crash sono conservative, senza doppi rimborsi. Scadenza/revoca sono verificate
anche durante l’inferenza.

Stato di ogni chiave (`status`): `ACTIVE`, `SUSPENDED`, `EXPIRED`, `REVOKED`, `RESERVED`
(vecchie identità master, mai autenticabili). Solo `ACTIVE` autentica. Sospensione e
revoca interrompono subito le richieste in coda e in corso di quella chiave; la
riattivazione conserva limiti e consumo. Una chiave revocata non si riattiva né si
modifica. `lastUsedAt` registra l'ultima richiesta ammessa. Le chiavi nello storico
contano nel limite di 256 finché non vengono eliminate con `forget`. Il segreto nuovo è mostrato una volta, mai nei log;
registro e usage persistono nei dati privati Android insieme ai digest.
## Strumenti

API e configurazione degli esecutori in [tools.md](tools.md). `GET /api/tools`
restituisce stato reale e policy; `POST /api/tools/runs` ammette codice JavaScript
o ricerca web configurata. Le approvazioni sono esclusivamente native master.

`POST /mcp` espone gli stessi tool integrati come server MCP stateless
(JSON-RPC 2.0, un messaggio per POST): metodi `initialize`, `ping`, `tools/list`
e `tools/call`; le notifiche senza `id` ricevono `202` vuoto. Vale la stessa
autenticazione a chiave e lo scope `inference:submit`. Sono elencati e chiamabili
solo i tool con policy ALLOW e senza binding progetto/chat; `tools/call` passa
dal broker, attende al massimo 30 s e non aggira mai un'approvazione ASK.

## Modelli e skills del master (revisione UX)

Solo canale nativo, nessun privilegio admin trasferibile tramite chiave:

- `GET /api/admin/models`: libreria, selezione, task e download.
- `POST /api/admin/models/search` con `{query}`; `/variants` con `{repository}`.
- `POST /api/admin/models/download` con `{repository,revision,path}`.
- `POST /api/admin/models/download/pause`, `/resume`, `/cancel` con `{}`.
- `POST /api/admin/models/{id}/load`, `/unload`; `DELETE /api/admin/models/{id}`.
- `PUT /api/admin/huggingface-key` con `{secret}` (vuoto rimuove, write-only).
- `PUT /api/admin/model-limit` con `{maximumBytes}`.
- `GET /api/admin/skills`; `POST` crea, `PUT /{id}` aggiorna con
  `{name,source,content,enabled}`; `DELETE /{id}` elimina.
- `DELETE /api/admin/skills/node/{owner}/{name}`: rimuove solo la voce di quel proprietario
  (`shared` per le condivise); senza proprietario, 400 `OWNER_REQUIRED`.
- Un client può creare solo skill private, con approvazione del master; massimo 8 per utente.
  Non può sovrascrivere skill condivise, pacchettizzate o di altri utenti.

`GET /api/capabilities` include descriptor da GGUF, dichiarazioni separate dal
supporto runtime testuale. Dettagli e limiti in [model-library.md](model-library.md).
`PATCH /api/profile` accetta `approvalMode`: `ask`, `auto_read`, `auto_allowed`,
con semantica in [tools.md](tools.md). Il payload di generazione non concede
approvazioni né permette di inserire skills di sistema.
`PATCH /api/chats/{id}` con `{archived:boolean}` archivia/ripristina solo chat
dell'utente. Una chat continuata viene riattivata e ordinata in cima.

## Coding projects (Chat / Work)

Authenticated, owner-scoped personal storage, available to master and clients.
Project/file content never grants node or tool permissions. JSON bodies use the
existing64KiB transport limit; every project has at most64 files/256KiB text,
32KiB per file, and each user at most32 projects. Paths are virtual relative
paths, with no host filesystem mapping. New files use expectedVersion0;
subsequent writes/deletes require the last file version (409 FILE_CHANGED on
conflict). Quota errors use413 PROJECT_LIMIT; foreign/missing projects use404.

| Method | Route | JSON body |
| --- | --- | --- |
| GET | `/api/projects` | — |
| POST | `/api/projects` | `{"title":"Example"}` |
| GET | `/api/projects/{id}` | — |
| PATCH | `/api/projects/{id}` | `{"title":"New title"}` |
| DELETE | `/api/projects/{id}` | —; deletes files, preserves conversations |
| POST | `/api/projects/{id}/files/read` | `{"path":"src/main.js"}` |
| POST | `/api/projects/{id}/files/write` | `{"path":"src/main.js","content":"print(42)","expectedVersion":0}` |
| POST | `/api/projects/{id}/files/delete` | `{"path":"src/main.js","expectedVersion":1}` |

Chat creation (`POST /api/chats` and `/api/chats/archive`) accepts optional
`projectId`. It must name the caller’s project and is preserved through branches
and migration. Existing chats and history-off behavior are retained. Work Run
uses existing `/api/tools/runs` with code.execute/python.execute and normal node
policy; files are not automatically executed or attached to every model prompt.

## Backup della cronologia

Export/import autenticati e isolati per owner, senza ammissione di job o esecuzione
strumenti. JSON versionato, trasferimento a chunk nel limite64KiB e SHA-256; commit
con nuovi ID, conservazione dei collegamenti Chat/Work e journal di recupero.
Endpoint, limiti e gestione delle risposte perse: [history-transfer.md](history-transfer.md).

Asynchronous `/api/jobs` requests may set top-level `timeoutMillis` (integer
1–600000, default ten minutes). The deadline includes queue time and is enforced
without polling. Expiry returns `INTERRUPTED` with `deadlineExceeded: true` through
`GET /api/jobs/{id}`; partial output is kept, no automatic retry occurs, and actual
runtime exit is still required before the inference slot can be reused.
`timeoutMillis` and `remainingMillis` are also returned by that GET. Completion
and tool-conversation timeouts remain separate. See [deadline contract](job-deadlines.md).


For lost asynchronous admission replies, supply optional top-level `requestId`
(canonical lowercase UUID) on `/api/jobs` or `/api/conversations/runs`. Save it
before sending. Read `GET /api/admissions/{requestId}` with the same owner to
recover the original resource ID, then GET that job/run. Duplicate POSTs return409
and never dispatch again. Receipts are bounded, in memory and expire after one
hour;404 or restart does not establish the outcome. Never automatically retry an
uncertain POST. [Receipt states, quotas and chat behavior](admission-recovery.md).

## Incomplete saved metadata

Chat and project catalogs expose an additive `unreadable` owner-scoped ID array. Readable metadata remains available; operations needing complete reference information fail explicitly. See [workspace integrity](workspace-integrity.md).

For compatible text completions, a prompt-provided reasoning opening marker is
restored once alongside visible generated text, using the effective personal
thinking effort and the loaded model capability. Client stops inspect generated
text, and usage remains the runtime counters. Empty output stays empty, including
an immediate stop or failure without text. Interrupted reasoning can remain
partial; no closing marker, answer or successful completion is fabricated.
This framing adds no reasoning field, tool approval or automatic continuation.

## User skills and per-chat selection

Each identity (the phone master, a client key) lists and changes only its own skills. Every route needs `inference:submit`.

- `GET /api/skills`: visible user/shared guides (`name`, `description`, `source` = `shared` or `own`, `customized`, `defaultOn`), `defaultsOff`, and `packaged` (empty: no packaged guides are shipped). The former preconfezionate guides live in the app system harness, not in this catalog.
- `GET /api/skills/{name}`: full text fields `description` and `content`. Names the identity cannot see are 404.
- `PUT /api/skills/own/{name}` and `DELETE /api/skills/own/{name}`: the identity's own guides, body `{description, content}`.
- `PUT /api/skills/custom/{name}` refuses new copies because no packaged guides are shipped; `DELETE /api/skills/custom/{name}` only removes a legacy copy record if one is present.
- `GET` and `PUT /api/chats/{id}/skills`: the guides a saved chat selected, body `{"skills": ["name", ...]}`. Other users' chats are 404.
- `POST /api/conversations/runs` accepts `skills` (list of names). Absent means the default: every visible guide not left off in the profile (`skillsOff`, set with `PATCH /api/profile`). Names are intersected with what the node allows; the model's index lists only those, and `skills.read` refuses any other name with a clear tool error.
- A `@name` in the latest user message preloads the text of that guide when it is selected and visible.

Skills grant no permissions. The system harness is English (checked by `BuiltinSkillsEnglishChecks`).

## Concurrency, preemption and limits (hardening)

- Completions (`/v1/chat/completions`, `/v1/messages`, `/v1/responses`): at most 2 simultaneous responses per key (`COMPLETION_CONNECTION_LIMIT`, 429 with `Retry-After`); all keys together may hold the queue's slots plus its waiting room, so queue priorities decide first. The master is never limited.
- Blocking audio calls (`/v1/audio/transcriptions`, `/v1/audio/speech`): 2 per key; `/v1/images/generations`: 1 per key (`AUDIO_CONCURRENCY_LIMIT`, `IMAGE_CONCURRENCY_LIMIT`, 429 with `Retry-After`). When the client disconnects (the phone probes the socket) the route cancels its job and answers `CLIENT_DISCONNECTED`; routes cancel their own jobs without needing `jobs:cancel`.
- Master priority: a queued master job soft-stops a running client generation (single-slot mode). The client job returns to the queue if it produced no text, otherwise it fails with 503 `PREEMPTED` and `Retry-After`; the tokens produced are settled. A running master job is never preempted. Speech and image jobs already running are not preempted.
- A runtime failure mid-generation settles the tokens measured so far. A key revoked while submitting gets 401 `IDENTITY_REVOKED`.
- `PATCH /api/me/limits`: a key may lower `maximumTokens` / `dailyTokenLimit` and raise them back, never above the values the master set (400 otherwise).
- Project file writes use the route limit (up to the file record limit), not the 64 KiB default; `413` names the real limit.
- The phone sends the exact status codes of the gateway (502, 507 included). Rate limits and authentication are decided before the request body is read.
- The history transfer of a committed import no longer blocks its owner.

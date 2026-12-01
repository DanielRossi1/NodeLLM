# Requisiti e architettura proposta

Aggiornato il 13 ottobre 2026. Questo documento descrive l'architettura complessiva,
inclusi componenti futuri. Per il codice presente e le verifiche effettive vedere
[verifiche e limiti](verification.md).

## Requisiti confermati

- Il telefono ospita un server di servizi AI e una chat utilizzabile localmente.
- Servizi esterni possono usare le API del telefono.
- Nessun training o fine-tuning.
- Sfruttare l'accelerazione disponibile, con verifica sul dispositivo.
- Input testuali, immagini e video; ricerca web anche di immagini.
- Esecuzione di codice in sandbox, ricerca web e deep research.
- Collegamento a server MCP e gestione delle skills.
- Configurazione di parametri di inferenza e system prompt.
- Coda globale a priorità, con priorità delle API configurabili.
- Un unico master sul telefono accede alle impostazioni avanzate.
- Supporto di utenti ordinari e controllo di tool permission/access permission.
- UI moderna, colorata, pulita e veloce, con temi dark e light.
- Build, installazione APK e test USB autorizzati; rilevare la disponibilità attuale.
- Android senza root; linguaggi della sandbox da precisare per runtime.
- UI locale accessibile anche da browser in LAN.
- Priorità sia per endpoint sia per chiave/client, configurabili dal master.
- Prima versione testuale; immagini e video previsti come estensioni.

## Decisioni ancora necessarie

1. Hardware identificato via ADB: Samsung SM-A528B; dettagli e limiti delle letture
   nel registro di verifica non distribuito. Compatibilità dei runtime e risorse durante inferenza da verificare.
2. Eventuali backend remoti opzionali; baseline corrente interamente locale.
3. Eventuale accesso VPN/Internet oltre alla LAN richiesta.
4. Linguaggi/librerie della sandbox e isolamento verificabile senza root.
5. Limiti iniziali per utenti, code e media.
6. Eventuale audio nei video; trascrizione e generazione vocale non ancora richieste.
7. Servizi di ricerca, eventuali credenziali e budget per provider a pagamento.

## Componenti proposti

```text
Chat locale / client API
          |
Autenticazione + autorizzazione + limiti + validazione input
          |
Registro lavori persistente + scheduler globale
          |
Orchestratore conversazioni / ricerca / strumenti
       /              |                 \
Inferenza        Broker strumenti     Media pipeline
CPU/GPU/NPU      Sandbox/Web/MCP       Immagini/Video
          \           |                 /
        Eventi, risultati e artefatti per utente
```

UI e HTTP condividono gli stessi servizi applicativi: nessun percorso privilegiato
implicito per la chat. Autorizzazione prima dell'ammissione in coda e prima di ogni
accesso a strumenti o risorse. Le credenziali dei provider restano nel broker.

Base implementata: host Android Kotlin, UI web condivisa fra WebView locale e browser LAN,
core separato dalla piattaforma, server integrato e adapter di inferenza nativi.
Versioni della toolchain e pin di llama.cpp sono riportati nel registro di verifica non distribuito.
Nessuna dipendenza desktop o da display server nel percorso di inferenza.

## Inferenza e modelli

- Registro modelli con formato, provenienza, checksum e capacità effettive.
- Adapter distinti per generazione testuale, visione e altre modalità.
- Scoperta dell'hardware e probe delle capacità; nessuna NPU data per scontata.
- CPU come baseline; GPU/NPU abilitate dopo compatibilità e misure.
- llama.cpp/GGUF implementato come adapter CPU ARM64; smoke test passato sul target.
  LiteRT-LM rimane un possibile adapter alternativo, non implementato.
- Nessun fallback remoto senza politica esplicita del master e visibilità utente.
- Solo parametri supportati dal backend, con limiti server e valori effettivi visibili.
- Template del modello e system prompt versionati, senza modifiche globali dagli user.
- Budget condiviso per pesi, KV cache, media e memoria temporanea.
- Quantizzazione da scegliere dopo modello/hardware: nessuna promessa di speedup.

## Coda e priorità

Una sola autorità di scheduling per chat, API e passaggi degli agenti.
Prima versione implementata nel core: un'inferenza locale attiva; concorrenza aggiuntiva solo
dopo misure di memoria, latenza e temperatura.

- Priorità assegnata dal server; i client non possono autoattribuirsi privilegi.
- Politica composta da priorità endpoint e client, entrambe confermate dall'utente.
- FIFO a parità di priorità, aging entro limiti e quote eque per utente.
- Limiti di coda globali/per utente, token, durata, dimensioni media e tool call.
- Backpressure esplicita, timeout, cancellazione e disconnessione gestiti.
- Un lavoro di ricerca rientra in coda a ogni passaggio di inferenza.
- Le attese di rete e di approvazione non trattengono il motore di inferenza.
- Nessuna promessa di interrompere/riprendere una generazione: dipende dal backend.
- Ammissione adattata a pressione di memoria, stato termico e alimentazione.

Stati proposti: queued, running, waiting_tool, waiting_approval, completed,
failed, cancelled, interrupted. Transizioni atomiche; al riavvio i lavori in corso
diventano interrupted. Nessuna ripetizione automatica di strumenti con effetti
esterni. La cancellazione deve liberare le risorse prima del lavoro successivo.

## Media e ricerca

- Upload validati per contenuto, dimensioni, tipo, risoluzione e quota.
- File e derivati isolati per utente; limiti prima e durante la decodifica.
- Immagini elaborate soltanto da modelli dichiarati compatibili.
- Video: budget di durata/fotogrammi, campionamento con timestamp e progressi.
- L'analisi a fotogrammi non implica comprensione temporale nativa; dichiararla.
- Audio del video separato e opzionale, da definire.
- Ricerca immagini con preview, URL sorgente e metadati di attribuzione disponibili.
- Ricerca web tramite provider sostituibile, fetch limitati e contenuti non fidati.
- Deep research con piano, budget, fonti, risultati intermedi e annullamento.
- Egress dei fetch controllato: impedire accessi accidentali a servizi interni.

## API e UI

API implementate: lavori con polling, lista modelli e sottoinsieme testuale
`/v1/chat/completions` con JSON o SSE sulla stessa coda globale. Formati,
limiti, timeout e cancellazione sono descritti in [api.md](api.md).
Le API strumenti con broker, approvazioni master native, JavaScript isolato e
adapter Brave Search sono implementate; limiti e prove in [tools.md](tools.md).
Media, tool call del modello, MCP, skills e deep research restano da integrare.

Il confronto del sorgente Unsloth (riferimento interno non distribuito) fissa l'ordine successivo:
contratto transcript/tool → adapter template e parser verificato → orchestratore
gateway → provider/fetch → eventi persistenti → workflow research/MCP.
Il ciclo deve essere backend e condiviso fra UI e API. Ogni continuazione del
modello rientra nella coda globale; attese tool/approvazioni liberano lo slot AI.
Il broker corrente conserva la propria autorità sui permessi; nessun contenuto
generato o recuperato modifica identità, policy o budget del chiamante.

UI presente: Chat, Profilo, Impostazioni personali, Modelli e Strumenti; sul
telefono anche Stato, Impostazioni server, Coda e Client/API key. User vede soltanto
funzioni autorizzate e proprie attività; master gestisce utenti, chiavi, modelli,
priorità, rete, parametri, permessi e diagnosi. Stato server e motore sempre chiari.
Temi light/dark, contrasto leggibile, navigazione adattiva e progressi streaming.

## Ordine di implementazione e validazione

1. Core di identità, policy e scheduler con test su host.
2. App, chat streaming e API autenticate sullo stesso core.
3. Inferenza locale baseline e caricamento modelli; poi accelerazione.
4. Media input, tool broker, sandbox e ricerca immagini/web.
5. MCP, skills e deep research con budget e permessi.
6. Misure sul telefono e verifica del servizio a schermo spento.

Verificare separazione utenti, escalation ruoli, revoca permessi, aging, quote,
cancellazione, recovery e strumenti con effetti esterni. Per i media verificare
shape, dtype, range, canali e timestamp; confrontare baseline/accelerazione con
errori numerici e metriche di compito, quando le uscite sono confrontabili.

Benchmark: hardware/OS/runtime/build, precisione, batch, input, thread, condizioni
termiche, warm-up, TTFT, prefill/decode, mediana/P90/P99, throughput, RAM di picco,
pre/postprocessing e trasferimenti. CPU/acceleratore/potenza quando misurabili.
Smoke test CPU passato sul telefono; prestazioni sostenute, qualità del modello
e compatibilità GPU/NPU rimangono da misurare e validare.

## Fonti tecniche consultate

- [llama.cpp Android](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md)
- [llama.cpp OpenCL](https://github.com/ggml-org/llama.cpp/blob/master/docs/backend/OPENCL.md)
- [LiteRT-LM Android](https://developers.google.cn/edge/litert-lm/android)
- [Restrizioni Android 15](https://developer.android.com/about/versions/15/behavior-changes-15)
- [MCP authorization](https://modelcontextprotocol.io/specification/2025-06-18/basic/authorization)

Le fonti descrivono possibilità dei runtime, non certificano il telefono target.

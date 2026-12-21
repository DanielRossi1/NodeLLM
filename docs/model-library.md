# Libreria modelli e download

Il master gestisce i modelli dalla pagina Modelli sul telefono. I browser e
servizi esterni leggono solo le capacità del modello attivo. Il canale HTTP
risponde 403 a tutte le API amministrative, anche con una chiave valida.

La libreria conserva più GGUF importati o scaricati: nome, dimensione, SHA-256,
metadati, data, provenienza, revisione e licenza quando pubblicata dal repository.
Caricare un file sostituisce il modello attivo, senza eliminare quello precedente.
La modifica avviene solo con motore inattivo. Se il caricamento fallisce il vecchio
handle resta disponibile. Una selezione non persistita tenta il rollback.

Le capacità derivano dall'header GGUF v3: tokenizer/vocabolario per testo, flag
encoder per immagini/audio quando presenti. La UI distingue dichiarazione del
file da capacità del runtime: il runtime distribuito è testuale CPU ARM64.
Un nome che contiene “vision” non abilita input immagini/video. Non viene
riconosciuto un template strumenti nuovo in base al nome del repository.

La revisione corrente del sorgente conserva editor preset, modifiche non
salvate e sezioni aperte quando si aggiorna la libreria. Il testo del pulsante
Save segue il modello attualmente caricato: un refresh aggiorna soltanto
l’indicazione, senza salvare o ricaricare. Salvataggio e reload restano azioni
esplicite. I controlli su DOM browser e API sintetiche non dimostrano il
comportamento del ciclo di vita Android.

La libreria elenca anche file modello incompleti o non registrati. La pulizia
richiede conferma esplicita del master e nomi selezionati; ricontrolla quali
file risultano ancora non registrati. Modelli registrati nel frattempo e file
di download `.partial` non vengono rimossi da questa azione. Le operazioni
di import/caricamento e i download attivi impediscono la pulizia. Il recupero
dei journal di cancellazione resta distinto. I casi sintetici host verificano
selezione dei nomi e registrazione tardiva; la funzione non ha ancora una
prova dedicata sul telefono.

## Hugging Face

Ricerca pubblica e lettura varianti attraverso l'API ufficiale. La selezione viene
fissata a un commit di 40 caratteri e richiede il SHA-256 LFS pubblicato. GGUF
suddivisi in più file o senza checksum pubblicato restano non selezionabili.
Catalogo massimo 20 repository e 128 varianti; la prima pagina del tree è
limitata e dichiarata nella UI. Non è un catalogo completo di tutti i file Hub.

Download nel servizio foreground: un trasferimento alla volta, progresso,
pausa/ripresa via Range, annullamento. Il journal privato viene scritto
atomicamente. Dopo un'interruzione il master deve riprendere esplicitamente.
Dimensione e SHA-256 sono verificati prima del commit nella libreria, insieme
all'header GGUF. Il caricamento nel runtime rimane una verifica separata.

Limite configurabile in Amministrazione → Configurazione → Download modelli
(«Download limit per model»), 64 MiB–32 GiB. Se il master non ne imposta uno, il
limite è automatico: lo spazio libero del telefono meno 4 GiB di riserva, con un
minimo di 2 GiB e un massimo di 32 GiB. Un valore scelto dal master resta invariato.
Il limite riguarda solo la dimensione del file, non la RAM: un file più grande della
RAM è un verdetto separato (adatto solo con streaming, o insufficiente) e non viene
bloccato per questo. Un file oltre il limite compare come «Above the download limit»
con il motivo e il percorso per modificarlo; un download rifiutato resta visibile sulla
scheda del file, non scompare in silenzio. Lo spazio disponibile deve coprire il residuo più
64 MiB; si usa spazio libero conservativo e non si eliminano cache di altre app.
Il token HF opzionale è cifrato con Android Keystore e non restituito alla UI.
TLS di sistema, HTTPS verso huggingface.co e CDN hf.co; il bearer non viene
propagato alle CDN. Repository privati/gated richiedono un token con accesso
che l'utente abbia già ottenuto su Hugging Face.

Questa revisione non misura un miglioramento di prestazioni, non quantizza
nuovamente i pesi e non abilita GPU/NPU. La stima KV in ModelDescriptor è
teorica F16; non è una misura di RAM totale o memoria di picco durante lo switch.

## Architetture con patch e template a system fisso

Il motore Android si compila da `build/llama-patched/` quando esistono patch in `native/patches/`
(`tools/llama-source.sh`); il sorgente fissato non viene modificato. Patch attuale: architettura
`limite` (Limite 1B Violetto, community `Tdamre`, Apache-2.0), validata su host e telefono.
Se il template di chat rifiuta qualsiasi system tranne il proprio, il modello viene marcato
`fixedSystemPrompt` e il nodo non invia system prompt, istruzioni personali né skills: è un limite di
quel modello. Limite è un modello matematico a domanda singola, migliore in inglese.

## Memoria e preset per modello

Ogni modello locale mostra dimensione dei pesi, contesto del proprio preset,
KV F16 e RAM disponibile misurata dal sistema. Per le varianti Hub la stima
precede il download: vengono richiesti solo i primi 256 KiB dell'header, con
Range progressivi fino a 16 MiB se necessario. Revisione e dimensione sono
fissate; i metadati remoti restano esplicitamente non verificati fino al download
completo e al confronto SHA-256. Un errore di stima permette comunque un
download esplicito, soggetto ai limiti ordinari.

La formula corrente copre l'attenzione uniforme dell'architettura GGUF `llama`:
`contesto × layer × teste KV × (dimensione key + dimensione value) × 2 byte`.
Per altre architetture o metadati mancanti KV e somma restano sconosciuti.
La somma pesi + KV esclude buffer, overhead del runtime, mmap e picco dello switch;
non è una previsione affidabile di memoria libera né garantisce il caricamento.

Il master apre **Preset del modello** nella sua scheda locale e configura:
contesto, thread, system prompt, massimo output, temperatura, top_p, top_k,
min_p, repeat penalty, finestra di ripetizione e seed opzionale. Il preset è
persistito atomicamente per ID del modello. Contesto/thread diversi da quelli
caricati entrano in vigore al successivo caricamento; la UI lo indica. Se
contesto/thread coincidono, prompt e sampling vengono aggiornati a motore inattivo.
Il modello resta disponibile durante un errore di salvataggio/caricamento.

La chat e le API ereditano i valori del modello attivo quando il chiamante
non specifica un parametro. Un client può scegliere parametri di generazione
nei limiti della sua chiave, ma non modificare il preset master. Il massimo
output implicito è ridotto al limite per richiesta della chiave; un valore
esplicito fuori quota viene rifiutato. I client vedono i valori effettivamente
caricati in Modelli e nelle capacità, senza prompt master o diagnostica del server.
La configurazione del motore è stata spostata qui da Amministrazione per evitare
controlli duplicati; i vecchi endpoint nativi sono mantenuti compatibili.

API solo native: `GET/PUT /api/admin/models/{id}/preset` e
`POST /api/admin/models/estimate` (`repository`, `revision`, `path`, `contextSize`).
Il corpo PUT contiene `contextSize`, `threads`, `systemPrompt` e `generation`
con gli stessi nomi camelCase di `/api/jobs` documentati in [api.md](api.md).

Fonti: [API Hub](https://github.com/huggingface/hub-docs/blob/main/docs/hub/api.md),
[download Hub](https://huggingface.co/docs/huggingface_hub/en/package_reference/file_download),
[CDN ufficiali](https://github.com/huggingface/hub-docs/blob/main/docs/hub/datasets-downloading.md).
Evidenze di test e limiti ancora aperti in [verification](verification.md).

## Modelli di riconoscimento vocale (stt, 17 dicembre 2026)

Un modello whisper.cpp è un file ggml `.bin`, non GGUF; è un tipo di libreria a sé (`stt`), mai un modello di chat.
Stato: verificato su host; non verificato sul telefono.

- Ricerca e varianti: la ricerca Hugging Face aggiunge i repository con nome whisper (ricerca senza filtro GGUF, ogni
  variante è poi verificata dal listing); i file `ggml-*.bin` vengono elencati con dimensione e SHA-256 LFS al commit fissato. Un file
  senza checksum pubblicato non è selezionabile. Download, ripresa via Range, verifica SHA-256 ed eliminazione fisica sono gli stessi
  del GGUF; `ModelFileNames` sceglie l'estensione, `ModelDescriptor.describe` il lettore.
- Identificazione: il tipo deriva dall'header ggml (magic `ggml`, undici int32 di iperparametri; `SpeechModelHeader`, whisper.cpp
  v1.9.6), mai dal nome. Vocabolario di almeno 51865 token = multilingua; 51864 = solo inglese, mostrato in modo esplicito.
- Stima RAM (ESTIMATE, `SpeechMemory`; residente per i verdetti del modello di chat, vedi `automatic-limits.md`): pesi = dimensione del file; cache decoder self e cross in F16; punteggi di attenzione
  dell'encoder; attivazioni; margine di runtime. Verificata entro il 10% della tabella di memoria del README di whisper.cpp
  (`SpeechModelChecks`). Il verdetto pre-download e la scheda usano la stima; non è una misura.
  Il modello di parlato convive con il modello di chat, che non viene scaricato: il verdetto confronta la stima con la RAM libera ora.
- Selezione: il master sceglie un solo modello di parlato in Modelli (`PUT /api/admin/models/speech` con `{"id": "..."}`, `{"id": null}`
  per annullare). La scelta è in `speech-model.json` nella cartella dei modelli (scrittura atomica). Selezionare non carica nulla;
  caricare un modello `stt` nel motore di chat è rifiutato.
- Interfaccia per la fase 3: `ActiveSpeechModel.current()` in `gateway`, vedi [speech.md](speech.md).

Compatibilità: il campo `speech` del descrittore è opzionale; la versione del lettore è 12 (`RegistryShapeChecks` aggiornato).
I registri scritti dalla versione 11 vengono riletti dal file (`ModelDescriptorRefresh`) e restano validi; un registro senza il campo
carica con `speech` assente (`SpeechModelChecks`, `legacyRegistryLoads`).

Aggiornamento 17 dicembre: il modello di parlato selezionato conta come componente residente per i verdetti del modello di chat
(Carica, pre-download e limiti automatici, vedi `automatic-limits.md`); Stato lo mostra come «Speech-to-text model» con etichetta
estimate. Nessuna misura nativa: la libreria whisper non espone la memoria del contesto. Il modello non viene scaricato tra un turno e l'altro:
resta caricato dalla prima trascrizione fino a cambio o arresto (stato del progetto, voce del 17 dicembre).

## Kind filter counts (17 December 2026)

The badges All / Text / Image generation / Speech count exactly the rows each list shows (`filterCount` and `inFilter` in
`web/model-kind.js`). Vision projectors are listed under Text and All, so they are counted there. Hugging Face search closes the
soft keyboard on submit and scrolls the results to the top, so the results are not squeezed into the strip above the keyboard.

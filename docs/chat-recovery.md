# Recupero della vista e prompt personali

Integrazione del 14 ottobre2026. Il recupero riguarda la vista di
una richiesta già ammessa: non crea un nuovo job né ripete strumenti.

## Prompt salvati

Profilo → Personalizzazione ospita la libreria privata per utente. Usa nella
chat inserisce testo letterale nella bozza, chiedendo prima di sostituire una
bozza diversa. Non invia messaggi, cambia modello o concede permessi. La bozza
resta in memoria durante la navigazione; reset/cambio identità la eliminano.

I parametri sono per un solo invio esplicito; nome/default nei dettagli e
rimozione indipendente dal testo. Il thinking effort del composer prevale.
Il client legge il preset owner-scoped e pinna `presetVersion`: una modifica
successiva restituisce409 PRESET_CHANGED prima dell'ammissione. Client API
senza versione restano compatibili. Preset parametrico più strumenti viene
bloccato prima dell'invio finché i tool run non supportano quel contratto.

## Recupero job

Lo storico conserva jobId/stato, sottoposti a schema e ownership. I rami non
copiano gli ID operativi. Streaming salvato con checkpoint coalesciato2s e
quando la pagina diventa nascosta; le scritture usano serializzazione, epoch e
commit atomici già esistenti. Unload/process kill possono perdere l'ultimo
intervallo: il flush asincrono è best effort.

Alla riapertura: GET dello stesso ID; il watch nativo restituisce il prefisso
intero, che sostituisce il parziale invece di duplicarlo. Job terminale non
apre watch. Su errore di rete l'ID resta disponibile per ripresa manuale;
gli errori uguali non si moltiplicano.404 viene archiviato come INTERRUPTED:
richiesta non più disponibile, senza affermare quale sia l'esito sul server.
Il testo salvato rimane e la successiva riapertura non invia nulla.

Il ragionamento troncato di un job terminale è indicato come interrotto. Una
continuazione esplicita usa soltanto il testo finale parziale già visibile,
mai un prefisso di ragionamento non chiuso. Copia disponibile per quel testo;
rigenera resta riservato a risposte complete. Nessun replay automatico.

## Evidenze e limiti

`build/joint-p15-recovery/`: Kotlin/JS/HTTP PASS, build/lint, firma v2 e APK16KiB,
64 asset conformi e14 librerie native byte-identiche alla baseline misurata in quella prova.
Telefono SM-A528B Android17/SDK37: device/report PASS; prompts/report PASS per
Usa, testo inerte, zero invii automatici, un invio esplicito, versione pinnata,
nessuna mutazione profilo e409 stale. Reload durante jobRUNNING PASS: stesso ID,
zero nuove ammissioni, output finale esatto senza doppioni e riapertura stabile.
Force-stop PASS: stesso ID, prefisso salvato conservato (verifica SHA-256),
avviso interrotto, nessun replay e riapertura stabile. Profili/fixture ripristinati.
Firefox157.0.1 LAN PASS in lan-minicpm/browser/report.json: prompt/409,
azioni/rami,2048 record, maxDOM19 e delta0px, client senza privilegi master.
Ciclo tool nativo MiniCPM5/Python4503/reasoning/diniego/riapertura PASS; Limite
ripristinato dopo le prove, senza cambiare preset.
Tentativo lan/ sul modello Limite non soddisfa il fixture aritmetico e resta
FAIL conservato; MiniCPM selezionato per il test previsto, senza cambiare preset.

Il backend mantiene i job in memoria: non riprende la generazione dopo process
kill. Non è recovery completo né memoria infinita; archivio finito ancora
residente nel client. Baseline numerica storica invariata; i nuovi kernel CPU
hanno differenze di logits documentate separatamente in p3-cpu-variants.md.

I job asincroni hanno ora una deadline server indipendente dai client: dieci minuti
inclusa la coda, abbreviabile da `timeoutMillis` nell'API jobs. Alla scadenza lo
stato `INTERRUPTED` conserva il parziale e non invia nuovamente la richiesta. Lo
slot rimane impegnato fino all'uscita effettiva del runtime cooperativo.
Contratto, limiti ed evidenze distinte in [job-deadlines.md](job-deadlines.md).


## Prima della risposta di ammissione

Chat salva un UUID `admissionId/admissionKind` prima del suo solo POST quando la
cronologia è abilitata. Un errore di scrittura impedisce l'invio; history-off non
viene modificato e mantiene la correlazione solo nella sessione corrente.
Dopo una risposta persa usa GET `/api/admissions/{id}`: stesso job/run, nessun nuovo
invio. Se ancora incerta conserva token ed errore per il prossimo reopen;404 non
significa che il modello non abbia eseguito. Ricevute in memoria, limite1ora e
quote esplicite in [admission-recovery.md](admission-recovery.md). Rami e export
rimuovono questi campi; import li rifiuta. Prove native e Firefox con perdita
iniettata della risposta dopo una vera ammissione: `build/admission-recovery/final.json`.
Nessuna generazione o tool ripresi dopo process kill.


Stop durante il salvataggio del token, prima del POST, ora impedisce l'invio.
Il record cancellato non conserva ID operativo e non fa lookup al reopen. Per POST
già avviati resta il cancel differito sullo stesso ID e sulla stessa identità.
Prova nativa e Firefox con salvataggio reale sospeso: [lifecycle-reliability.md](lifecycle-reliability.md).

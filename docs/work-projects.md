# Chat / Work e Hugging Face

Richiesta15 ottobre: HF sezione dedicata, ombreggiatura legata al calcolo RAM,
selettore Chat/Work in alto, drawer con progetti nella modalità Work.

## Piano e revisione

Palette esistente: #eff4f1/#fffdf6/#173330/#00645b, dark#111e20/#8addcb.
Bricolage titoli, sistema per testo. Stima insufficiente: fondo soft e ombra
interna tenue, testo e controlli leggibili; nessuna opacità applicata al testo.
Fit positivo normale, ignoto con etichetta esplicita e nessuna finta compatibilità.
HF è una sezione sempre aperta con ricerca e varianti, dettagli RAM espandibili.
Stime remote automatiche in coda limitata, aggiornabili senza avviare download.

```
☰ [Chat | Work]                 modello
Chat: drawer cronologia
Work: drawer progetti → progetto → conversazioni / file
```

Progetti separati per owner, persistenza atomica, titoli letterali. Il selettore
non cambia modello, budget o permessi. Nessuna generazione automatica passando
fra viste, nessuna cartella del computer o sandbox extra implicita.
Il tipo di progetto è stato chiesto in modo opzionale; struttura iniziale per
conversazioni e documenti, estendibile senza migrare le chat normali esistenti.

Chiarimento utente: Work è uno workspace per sviluppare codice. Progetti con
file di testo, editor, assistenza dalla conversazione e Run esplicito nelle
sandbox JavaScript/MicroPython esistenti; niente shell Android/host implicita.
File virtuali owner-scoped, 256 KiB/file, 500 file e 8 MiB per progetto, 32 progetti. Archivi ZIP fino a 9 MiB compressi (8 MiB di progetto più 1 MiB di intestazioni, così un progetto pieno e incomprimibile si reimporta) e 600 voci; salvataggio via HTTP fino al limite di record (1,5 MiB JSON). Il modello scrive al massimo 32 KiB per file.
Salvataggi con versione e manifest atomico; conflitti409, percorsi relativi
senza traversal. Eliminare un progetto conserva le conversazioni in Chat.

## Comportamento e limiti implementati

- Work è uno workspace di codice virtuale del nodo, condiviso fra le sessioni
  dello stesso utente. Nessun accesso alle cartelle del computer, Git, terminale,
  installazione pacchetti o import multi-file nel runner.
- New project nel drawer; file e cartelle virtuali nell’albero, editor, Save file,
  Run file, Ask AI e Apply latest AI code. L’AI riceve il file soltanto dal
  comando esplicito Ask AI, che prepara una bozza senza inviarla. Apply copia
  l’ultimo blocco completo nella bozza dell’editor, previa conferma; non salva
  né esegue. I file non concedono permessi agli strumenti.
- Esecuzione del contenuto corrente di un singolo .js (QuickJS) o .py
  (MicroPython), usando il ToolBroker esistente e le policy del master. ASK
  richiede approvazione del singolo run; niente policy modificate dai test.
  Tool job ancora in memoria, nessun replay/ripresa automatica dopo kill.
- Cronologia normale separata dai progetti tramite projectId, mantenuto per
  salvataggi legacy, migrazione paginata e rami. La preferenza historyEnabled
  continua a valere: se disattivata, i file si salvano ma la conversazione no.
  Eliminare il contenitore progetto elimina i file; le chat restano in Chat.
- Modelli già caricati sono distinti dalle stime per un nuovo caricamento.
  Altri modelli locali ricevono l’esito dai dati RAM del nodo; per le varianti
  remote partono al massimo due letture metadata in parallelo. Cambiare lista
  ferma gli invii successivi; le letture già partite terminano. Refresh fallito
  elimina il vecchio esito remoto. RAM insufficiente ombreggiata, fit normale,
  ignoto esplicito. Il download resta possibile: lo spazio disco è distinto
  dalla RAM necessaria al caricamento. Nessuna garanzia sul picco di memoria.

## Verifiche

`build/work-projects/report.json` e `final.json`. Suite host/HTTP completa,
ProjectChecks (owner, riavvio store, path traversal, conflitti, quote, migrazione,
rami e cancellazione che conserva chat), Work context/Run races e RAM queue PASS.
Quota file corretta da400 a413 prima del rilascio; vecchio tentativo conservato.

WebView320/390/1024 light/dark: creazione progetto, file, Save, Run JavaScript
reale42 con policy normale, conversazione fixture persistita inerte, Apply solo
bozza e Save esplicito, conflitto409 e drawer progetti PASS. Nessuna generazione
all’apertura di Work o della conversazione fixture. Nuovi test DOM, non MotionEvent.

HF: sezione visibile e ricerca con focus; stima metadata reale
bartowski/SmolLM2-135M-Instruct-GGUF / IQ3_M, esito Likely to fit calcolato
(674270304byte contro2144710656 disponibili nel campione), senza download o
selezione. Stati fit/insufficiente sintetici verificano lo stile; non sono
misure di modelli caricati. Fixture DOM rimosse e tema ripristinato.

Firefox157 LAN: progetto/file dopo reload reale, Ask AI senza auto invio,
una conversazione reale MiniCPM5 nel progetto, separazione dalla cronologia Chat,
letture client→master e master→client404, viewport effettive320/1200 PASS.
Primo runner usava un modulo non autenticato del WebDriver, corretto nel realm
BiDi della pagina. Un secondo tentativo aveva history-off nel solo utente test:
rispettato nel prodotto; test di persistenza successivo con backup/enable/restore
verificato di quel profilo temporaneo. Tentativi e cleanup conservati.

Backup attuale privato e confronto finale di profilo/modello/tutti i preset e
hash esatti metadati; progetti/chat preesistenti conformi. Fixture progetti/file/
chat/client e profilo browser eliminati. Motore e14so invariati; baseline storiche
non ricatturate. Screenshot mobile/desktop rivisti, senza overflow orizzontale.

## Il modello scrive i file (16 ottobre)

Scelta dell'utente: "Il modello scrive da solo". Strumento `project.write_file` (percorso + contenuto,
≤ 32 KiB), offerto automaticamente nelle conversazioni di un progetto Work (nessun pulsante nel +).
Il progetto lo lega il server dalla conversazione (`project` verificato come proprio dell'utente); il
modello non può sceglierlo né uscire dal progetto (stesse regole di percorso dell'editor). Policy master
predefinita ASK, configurabile in Administration come gli altri strumenti; il profilo "Ask" chiede
conferma di ogni scrittura nella scheda dello strumento ("Creates or replaces <file> in this project").
Una scrittura approvata sostituisce la versione corrente. I file creati dal modello hanno
`createdBy: "model"` e il segno **AI** nell'elenco Files, che resta anche dopo modifiche dell'utente.
Test: `ProjectWriteChecks.kt`, `project_tool_checks.mjs`, `ToolParserChecks` (strumenti con più argomenti).

## Memoria di progetto — interfaccia (17 ottobre)

Nella vista Files, `AGENTS.md` alla radice ha l'etichetta **Project memory**;
le cartelle annidate non vengono confuse con quel file. Se manca, **Create
project memory** apre l'editor con le sole sezioni Preferences, Conventions,
Decisions e Commands. È una bozza modificabile: nessun salvataggio, invio,
generazione o esecuzione all'apertura. **Create file** salva esplicitamente
tramite l'endpoint file esistente con expectedVersion0. Una creazione
concorrente restituisce409 e conserva la bozza; non sostituisce il file nuovo.
Un file esistente viene sempre letto dal progetto e non riceve il modello.

La UI conserva palette, tipografia, file card e viewer di Work; la dicitura
identifica il ruolo del file senza aggiungere una nuova destinazione o un
editor separato. Le istruzioni del progetto non concedono permessi: caricamento
nel contesto e policy sono responsabilità del server. Verifiche private in
`build/project-memory-ui/`, regressioni in `tools/file_viewer_checks.mjs`;
compilazione congiunta e prove Android/LAN richiedono evidenze separate.

## Incomplete saved metadata

Readable project metadata remains accessible with a persistent unreadable-entry notice; unreadable entries still count toward the project limit. Shared-index corruption is an explicit failure. See [workspace integrity](workspace-integrity.md).

## import, rinomina, contesto

- Import dei file del progetto nelle esecuzioni di file: Python (vedi
  [micropython.md](micropython.md)), Lua (`require` con `?.lua` e `?/init.lua`,
  prima nella cartella del file, poi nella radice) e JavaScript (moduli ES: i file
  con `import` relativo o dalla radice sono risolti solo tra i file del progetto).
  Un file eseguito come modulo è in modalità strict: l'assegnazione a variabili
  non dichiarate, ora ammessa nelle run di script semplici, fallisce.
  Il limite di 128 file e 256 KiB vale per tutti i linguaggi. SQL non ha moduli.
- `project.move_file` (solo Work): rinomina o sposta un file con `path`, `to` e
  `overwrite` opzionale (`"true"` per sostituire un file esistente). Stesse
  approvazioni, token di base, cronologia e annulla dei file scritti: il vecchio
  testo e il testo sostituito restano nella cronologia. La card mostra
  «da → a», l'anteprima rifiuta una destinazione esistente senza overwrite, e
  Annulla ripristina il file di origine ed elimina la destinazione (o ripristina
  il testo sostituito).
- Contesto: quando il prompt non entra, la degradazione accorcia prima i risultati
  degli strumenti più vecchi del passo corrente (testa e coda con «[… N chars omitted]»),
  poi elimina i turni precedenti, poi i passi più vecchi del passo corrente,
  poi accorcia l'ultimo risultato. Fallisce solo se il messaggio utente più
  recente, da solo, non entra.

## riserva di output per passo

- Un passo Work riserva `min(risposta massima, max(1024, contesto / 4))` token di output
  (`ConversationBudget.stepReply`). Su un contesto da 8192 il passo riserva 2048 invece di
  4096: il prompt ha 6144 token invece di 4096. Il totale della run resta
  `risposta × passi` fino a 65536. La chat e le run senza progetto mantengono una sola risposta piena.
- Il limite di 1024 token per la chiamata strumento (`ReasoningBudget.TOOL_CALL_RESERVE`) è invariato,
  ma su un passo da 2048 il ragionamento alto è limitato a 1024 token, non 1536.
- Un passo Work che finisce per limite di output senza chiamate non termina più la run: il testo
  tagliato è conservato e il passo successivo riprende («continuazione», massimo 4 per run,
  almeno 256 token residui). Prima la risposta tagliata chiudeva la run come completata.
  Una chiamata strumento tagliata continua a essere rifiutata come prima (nessuna esecuzione).
- Il contesto automatico resta limitato a 8192 (`RuntimeLimits.AUTOMATIC_CONTEXT_CAP`); la RAM
  non è il vincolo, vedi [automatic-limits.md](automatic-limits.md).
- Verifica host: `WorkStepReserveChecks` e `WorkBudgetChecks` PASS, 73 check di conversazione PASS.
  Non verificato sul telefono.

## approvazioni, Undo, sicurezza dei file

- Cancellazioni dei file dell'utente sempre con approvazione. Prima di ogni cancellazione o sovrascrittura
  la versione precedente va in cronologia; le card concluse si annullano con Undo.
- Finestra di approvazione di 15 minuti. Il testo al modello la descrive; mentre si attende l'approvazione la
  scadenza del run è sospesa. Le card in attesa possono concludersi come Denied o Expired. Il nome e il percorso
  sono legati dal server, e Deny non richiede un controllo d'identità.
- Nei passi successivi di Work il ragionamento è limitato (256/512 token; il criterio preciso per passo non è documentato). Le frasi contraddette dai risultati dei tool sono marcate.
- Verifica host: `CHECK_EXIT=0` nelle prove di integrazione della serie. Telefono: prove parziali, non complete.
- Limiti noti: il modello può ancora dichiarare successi falsi e ripropone azioni negate; «Expires at» non era
  visibile sulla card in attesa. Il comportamento corretto è descritto nella sezione seguente.

## scadenza, turni brevi, grammatica, eliminazione dei run

- Approvazioni: i controlli Allow/Deny mostrano la scadenza; una chiamata identica a una negata non viene
  riproposta nello stesso run. Sul telefono: card «Denied» con risposta onesta e card in attesa
  ancora presente dopo 6 minuti.
- Turni brevi: SHORT solo per saluti, ringraziamenti e conferme in IT, EN, ES, FR, DE e PT, chiuso
  e mai dopo una proposta. Il blocco dei tool per i turni brevi è calcolato dagli strumenti aperti del passo; è stato corretto, perché prima la lista letta era vuota e il blocco non era attivo in produzione.
- Checkpoint: il confine del turno è trovato per ogni tipo di turno; «rifai» riusa il checkpoint
  (su telefono, «rifai» è passato da 984 s a 196 s).
- Grammatica dopo il campionamento: il vincolo è applicato dopo il campionamento; per Qwen3-0,6B
  su host il passo strutturato passa da circa 18 a circa 0,5 ms per token, la chiamata forzata da 330–500 a
  40–55 ms per token. Il passo forzato mantiene il ragionamento, con tetto di 64 token. REPETITION conserva il testo.
- Budget e stop: il budget delle chiamate conta solo quelle eseguite; chiamate duplicate nello stesso
  passo non vengono eseguite; i passi chiusi ricevono una risposta di riepilogo.
- Undo: la move legge il target e fa rollback in caso di errore; i messaggi di esito dicono quale file
  è stato annullato. L'import del test modificato è una card separata e non si annulla insieme.
- Eliminazione di una chat: i run collegati alla chat vengono rimossi con il purge. Il progetto eliminato
  non fa purge dei run che non hanno altri legami. Dettagli in [conversation-retention.md](conversation-retention.md).
- Verifica host: `CHECK_EXIT=0` e `BUILD_EXIT=0` per questa serie (APK `5ca84f50…`, `9c158648…`, `5f0ed1bb…`,
  `bd6c826f…`).
- Telefono (Qwen3.5-2B, verification records kept outside this distribution): A unittest PASS; B rinomina: Undo prima FAIL, poi parziale, infine PASS; «rifai» PASS con direzione sbagliata, poi FAIL, corretto con scrittura e cancellazione; C: FAIL, poi PASS; «ok» FAIL.
- Limiti aperti: «ok» può ancora finire con «The model finished without an answer.»; il modello usa scrittura e
  cancellazione invece della move; la qualità del modello 2B resta la voce principale.

## Limiti noti: esecuzione concorrente e pagina HTML salvata

- Esecuzione del codice: un solo processo `:sandbox` con worker a thread singolo; un'esecuzione nativa non è interrompibile. Il client ora serializza le esecuzioni (`SandboxSlot`): al timeout esterno la connessione viene chiusa, il processo isolato termina e la successiva parte subito su un processo nuovo, senza attendere il timeout della precedente. Il tempo di attesa in coda non consuma il timeout dell'esecuzione. Verificato su host solo per `SandboxSlot` (ordine, annullamento); il riavvio del processo sul telefono non è stato provato.
- Pagina HTML salvata: la CSP porta `form-action 'none'`; `navigate-to` non è supportato dai browser e non è usato. Uno script di guardia nella pagina blocca clic su link non `#` e invio di form. Uno script del modello che assegna `location` o apre finestre non è bloccabile in un browser standalone.

# Schede strumenti nella chat

Implementazione del 14 ottobre, criterio 5 di `chat-moderna.md`. Evidenze e APK
installato nel registro di verifica non distribuito; build e target restano verifiche distinte.

Una scheda ripiegabile per chiamata mostra argomenti, stato reale del broker,
consenso del nodo, risultato e fonti. Il tempo visualizzato va da tool_start a
tool_end e comprende coda/approvazione, quindi non è un benchmark dell'esecutore.
JavaScript e MicroPython condividono il controllo Codice nel composer.

Nel master, il consenso singolo o il diniego si danno nella chat senza dialogo
bloccante. La chiamata viene riletta dal broker e confrontata con nome/argomenti
completi mostrati; ID attivo, stato WAITING_APPROVAL, origine nativa e policy
restano obbligatori. I client attendono il master e non ricevono questi comandi.
Amministrazione mantiene le approvazioni degli altri client. Le preferenze
Chiedi/Auto lettura/Auto consentito non possono superare ASK/DENY del nodo per
un client esterno; il contratto di sicurezza del broker resta invariato.

Lo storico salva `toolDetails` con schema limitato e rigoroso; non concede alcun
permesso. Gli argomenti live completi sono fuori dalla serializzazione; un
record riaperto non può approvare né eseguire codice. I rami conservano soltanto
il prefisso selezionato e non riutilizzano runId eseguibili. Le vecchie righe tool
senza metadati restano leggibili come testo.

Snapshot visuali: budget 16000 byte JSON escapato per argomenti e risultato,
massimo 5 fonti, titolo 400 byte e URL intero entro 2048 byte escapati. Non si
tronca mai una URL in un link diverso. Se manca spazio, viene indicata la
visualizzazione parziale; output originale e transcript restano nel run del
backend, soggetto alla sua retention. La validazione dell'archivio applica
48000 byte complessivi ai dettagli e le quote esistenti (2048 righe/5 MiB).
Non è memoria infinita né archivio illimitato dei risultati.

Test: `tool_card_checks.mjs`, `tool_checks.mjs`, `WorkspaceToolChecks.kt`,
`tool-cards-ui-smoke.py` e `lan-smoke.py --tool-cards`. Fonti sintetiche verificano
resa/URL sicure; non equivalgono a una ricerca Brave reale, che richiede la
configurazione del provider. Modello → MicroPython → risultato finale sul target
è una prova separata, con consenso e diniego tramite UI effettiva.

Fixture modello controllata: temperatura 0, seed42, massimo64 token e solo
python.execute nella richiesta. Questi override riguardano soltanto i test,
non le preferenze/preset di produzione. Il comportamento del modello con
sampling libero può restituire codice senza chiamare uno strumento: questo
non è contato come esecuzione. La UI non può obbligarlo a decidere una chiamata.

# Rinomina delle conversazioni

Nel menu della cronologia aperto con pressione lunga, clic destro o Maiusc+F10,
Rinomina apre un dialog con il titolo attuale. Invio salva; Annulla, Escape o
il fondo del dialog chiudono senza modifiche. Un solo comando nel menu esistente,
senza pulsanti permanenti aggiunti alle righe. Il titolo è testo letterale,
con spazi esterni rimossi, massimo120 caratteri UTF-16 e senza controlli ASCII.

Il titolo appartiene alla famiglia: tutte le versioni presenti e future lo
condividono. La rinomina non cambia l'ordine delle chat, il contenuto, la versione
dell'archivio, il contesto del modello, le preferenze o i permessi. La ricerca per
titolo usa il nuovo valore. Non invia messaggi né riesegue strumenti.

## Contratto e persistenza

`POST /api/chats/{id}/title` accetta soltanto `title` e `expectedTitleVersion`
(intero non negativo). Una conversazione non appartenente al chiamante restituisce
404. La prima versione del titolo è0; ogni commit incrementa il contatore.
Un aggiornamento concorrente restituisce409 e il dialog richiede di riaprire
la cronologia: nessun retry che sovrascriva la modifica altrui.

`ChatTitles` conserva un record atomico separato per famiglia nella directory
privata dell'utente. Il record viene applicato alle letture degli archivi, senza
riscrivere tutti i manifest dei rami; un salvataggio dei messaggi con il titolo
precedente non può annullare una rinomina. L'ultimo ramo eliminato rimuove il
record del titolo. Finché non esiste una rinomina, i formati precedenti rimangono
leggibili senza migrazione. Le versioni dei messaggi e del titolo sono indipendenti.

Il client cattura il trasporto e l'identità all'apertura, ricontrolla l'utente
prima di salvare e ignora risultati tardivi dopo chiusura/cambio di sessione.
La rinomina di metadati già conservati è consentita anche con cronologia spenta;
non salva nuovi messaggi privati.

## Evidenze

- Host: `ChatTitleChecks`, `history_title_checks.mjs` e suite completa PASS in
  `build/history-rename/check.log` e evidenze locali non distribuite.
  Inclusi conflitti, isolamento, Unicode/HTML letterale, salvataggi vecchi,
  nuovi rami, riavvio, eliminazione e fallimento del commit atomico.
- Android: `HistoryTitleSmoke` PASS in
  evidenze locali non distribuite, senza modifiche di profilo,
  modello o generazione. APK `fc22929c8633e972c0330d09cf112831d43009647883ae2557b990b5198db932`.
- Firefox157 LAN: evidenze locali non distribuite, sezione
  `historyTitle`, PASS: menu/dialog, annulla, conflitto visibile, titolo condiviso,
  ricerca/riapertura, nessuna ammissione o scrittura profilo. Client fixture rimosso.
- Veri MotionEvent sullo stesso APK verificano la pressione lunga sui messaggi;
  il dialog di rinomina usa controlli DOM nella prova LAN. Non si deduce da questo
  una verifica fisica di ogni campo della rinomina sul telefono.

Restano distinti e aperti la ricerca nel corpo e l'export/import della cronologia.

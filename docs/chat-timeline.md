# Cronologia virtualizzata

Implementazione del 14 ottobre verificata su host, WebView e Firefox LAN.
Storage e runtime invariati: archivio paginato 2048 record/5 MiB, mentre
il client conserva ancora i record testuali della chat in memoria. Questa
modifica limita il DOM, non rende infinita la memoria del modello né
implementa il caricamento testuale lazy di singole pagine.

`message-window.js` calcola una finestra tramite altezze misurate e stime
soltanto di layout; nessuna conversione caratteri/token. Overscan 600px,
massimo 64 messaggi della finestra più un eventuale messaggio con focus.
`message-timeline.js` monta questi record e spaziatori prima/dopo o fra
segmenti; indici assoluti per copia/modifica/rigenerazione. Gli oggetti
archiviati non ricevono campi temporanei della vista.

ResizeObserver segue viewport/righe; scroll/resize sono raggruppati in
requestAnimationFrame. Altezza e stima sono memorizzate per record/larghezza,
senza rianalizzare il testo di tutti i record archiviati a ogni delta.
Durante lettura viene
ancorato lo stesso messaggio; al fondo si segue l'output. Un cambio di
larghezza conserva indice e offset nel messaggio, con clamp all'altezza.
L’ancoraggio automatico del browser è disabilitato. Durante la ricostruzione
gli spaziatori possono ridurre temporaneamente scrollTop: il ripristino usa
indice e offset catturati prima delle mutazioni, non il valore eventualmente
clampato dal browser. Il messaggio con focus resta montato anche fuori dalla
finestra; la riga non viene spostata nel DOM quando l'ordine non cambia. Stato dei pannelli
espansi mantenuto separato dai record. Cleanup rimuove listener/observer e
blocca i callback tardivi; ritornare dalla navigazione conserva posizione
finché resta la stessa conversazione in memoria.

Apertura: stato visibile, invio bloccato finché arriva la cronologia, stop
annulla il caricamento. Risposte o errori tardivi non entrano nella chat nuova.
Il pannello Chat viene mostrato subito dal drawer, senza una seconda
navigazione al termine di una richiesta già annullata.

Verifiche in build/chat-timeline/:
- loading-check.log: suite host completa, altezze variabili/2048 offset,
  cap 64+1, focus, race admission/save e apertura annullata con errore tardivo.
- loading-device/report.json: UI 140, estremi/cap 65/409, tastiera, colori,
  sandbox JS/MicroPython e HTTPS 8080 stabile PASS.
- report di caricamento della chat e della LAN (non pubblicati): fixture 2048,
  fork 1801, risposta finale del modello (2 caratteri, STOP), delta del messaggio letto
  0px. Focus, pannelli, resize, indici assoluti, originale e caricamento lento
  annullabile PASS. Massimo DOM rilevato 17 su WebView, 18 su Firefox157.0.1.
- loading-lan: copia/modifica/rigenera e versioni nuovamente PASS; privilegi
  master negati al client. Profili ripristinati, fixture cancellate.

Snapshot installato: loading-apk/app-debug.apk, SHA-256
`aaff72f19d473aec446fa0bffcba43506d291f40df2a3ff6e1ad02c72b8f451a`.
Asset conformi, tre librerie native byte-identiche alla revisione precedente;
nessun cambiamento al runtime o promessa di speedup. Build/lint, firma v2
e allineamento 16 KiB PASS. Altri contratti/evidenze nel registro di verifica non distribuito.

Regressione riprodotta nella verifica della chat: scrollTop poteva essere clampato
rimuovendo gli spaziatori; correzione tramite ancora logica assoluta, verificata
con l'ancoraggio e nelle verifiche finali sopra. Primo fixture cercava un record
fuori dalla vista: harness corretto per scorrerlo, senza aumentare il cap.
Non copre sintesi/checkpoint, memoria semantica o recovery dopo process kill.


Regressione sul nuovo APK fc22929c (15 ottobre):
`build/timeline-final/native/report.json` PASS, 2048 record e streaming reale
MiniCPM5, lettore fermo a0px, risposta2 caratteri STOP, massimo DOM osservato16.
`preservation.json` conferma profilo/preset/modello invariati e fixture eliminate;
nessuna scrittura profilo o selezione di un modello fixture. Suite host completa
PASS. Il runner usa SINGLE_TOP per non nascondere la WebView sotto una seconda
Activity, osserva la stessa promessa con polling e salva il report mentre lavora.
Resume accetta soltanto il titolo UUID già registrato e non riavvia l'Activity.
Tentativo iniziale del runner e recupero documentati nel registro di verifica non distribuito.

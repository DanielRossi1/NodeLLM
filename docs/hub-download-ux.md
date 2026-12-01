# Hugging Face: scegliere, capire, scaricare

Richiesta diretta17 ottobre: Download, Info prima di scaricare e progresso
visibile. Il flusso preserva le cinque pagine e la sezione HF sempre aperta.
Palette minerale/petrolio, titoli Bricolage e controlli di sistema esistenti;
allineamento a sinistra e azioni44px, senza una nuova pagina o dashboard.

`Repository [View files]` porta alla lista delle varianti selezionate, anche
quando ci sono20repository prima di essa. Ogni variante ha Download e Info.
Info apre dati letterali: repository/file, dimensione, licenza dichiarata,
revisione fissata, SHA atteso; metadata GGUF disponibili aggiungono architettura,
quantizzazione, contesto e input dichiarati. Campi ignoti restano espliciti;
non si deducono capacità vision dal nome e il runtime attuale resta testuale.

La stima RAM parte automaticamente con al massimo due letture contemporanee.
Il pulsante Download attende l'esito della stima; fallimento → Download without
estimate esplicito. Insufficienza RAM non è un blocco allo storage. Varianti
senza checksum/suddivise o oltre il limite configurato non sono scaricabili.
Info non avvia download, caricamenti o generazioni. Dati HF e nomi restano testo.

Il progresso compare subito sotto la ricerca, prima dei risultati: byte ricevuti,
percentuale e barra basata sul totale dichiarato. Verifying SHA-256 usa una barra
indeterminata e non equivale a Download verified. Solo COMPLETED indica il modello
verificato nella libreria; il caricamento resta un'azione separata. Pause, Resume e
Cancel sono azioni esplicite, senza ripresa dopo kill. Gli aggiornamenti mantengono
lo stesso elemento progress e i controlli, evitando perdita di focus nel polling.

Prove e limiti in build/hub-autonomy/: regressioni DOM, vero browser con protocollo
nativo simulato e dati sintetici, build/target riportati separatamente. Una barra
sintetica non è prova di trasferimento Hugging Face o lifecycle sul telefono.

# Ragionamento e scorrimento della chat

Richieste P13/P14 del 14 ottobre: ragionamento e scroll della chat.
Il gateway raccoglie il ragionamento esplicito per turno come dati della vista,
mai come chiamata, istruzione o autorizzazione. La UI lo mostra nei dettagli
chiusi per default, insieme al thinking dei job quando effettivamente restituito.
Se manca, lo dice nei soli dettagli senza inventare pensieri. Non si afferma
che effort basso disabiliti il ragionamento in tutti i modelli.

Snapshot della vista: massimo24000 byte JSON escapati (anche come Gson) nel
campo reasoning, con reasoningTruncated e avviso. Lo storico valida tipo,
budget e booleano; quote2048/5MiB e ownership invariati. Il ragionamento non
entra nella preparazione del contesto né nella copia della risposta finale.
Se testo escapato + metadati non entrano nei64KiB del PATCH, il testo viene
commesso come incompleto e i metadati finali in un PATCH separato. Unicode e
controlli non spezzano la serializzazione; manifest e versioni restano atomici.

Invio porta al messaggio appena scritto. Apertura dal drawer parte dal fondo.
Durante la risposta si segue finché si resta in fondo; scorrendo sopra il
messaggio letto mantiene posizione e compare il pulsante dei messaggi recenti.
Il pulsante è44px, accessibile da tastiera e senza animazione forzata.
L'ancoraggio a identità/posizione reale resta valido con stime variabili,
inserimento di schede, pannelli espansi e righe placeholder nascoste.

Prove: reasoning_checks.mjs, rendering_checks.mjs, chat_archive_checks.mjs,
WorkspaceToolChecks, timeline-anchor-smoke.py, timeline-ui-smoke.py e
ToolCards --reasoning. La fixture con strumenti usa un modello reale con
medium, temperatura0 e max512; la prova client resta nei limiti della chiave.
Evidenze e APK effettivamente validato nel registro di verifica non distribuito, senza confondere build,
host e telefono. Il testo dell'archivio finito è ancora in memoria nel client.

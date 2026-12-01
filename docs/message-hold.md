# Menu dei messaggi con pressione lunga

Richiesta dell’utente del 14 ottobre 2026: azioni stile WhatsApp, senza ellissi
visibili. Correzione successiva: Elimina deve rimuovere anche la risposta del
modello. Verifiche e limiti in [verification](verification.md).

- Pressione di 600 ms sul testo con touch/pen apre un piccolo menu vicino al
  punto premuto, limitato al viewport. Il messaggio selezionato è evidenziato.
  Tocco breve, movimento oltre 8 CSS px, scroll, rilascio, cancel e uscita
  annullano l’attesa. Link, summary, bottoni e campi mantengono le proprie azioni.
- Da desktop: clic destro, oppure focus sul messaggio e Maiusc+F10/ContextMenu.
  Escape chiude e restituisce il focus senza spostare lo scroll. Nessun ⋯.
- Domanda: Copia, Modifica e reinvia, Elimina. Risposta completa: Copia,
  Rigenera, Elimina. Risposta interrotta: Elimina e Copia quando esiste testo
  finale. Strumenti/placeholder non hanno azioni autonome o permessi impliciti.
  Durante invio/apertura/generazione le azioni sono disabilitate.
- Elimina chiede conferma: rimuove la domanda precedente e tutti i record fino
  alla domanda successiva, inclusi risposta, ragionamento e strumenti di quello
  scambio. Selezionare domanda o risposta identifica lo stesso scambio.
  Le altre domande e le altre versioni della chat restano intatte. Non genera,
  non rigenera e non ripete strumenti. La vista cambia dopo il commit riuscito.

`POST /api/chats/{id}/remove` riceve `expectedVersion` e `index` interi esatti.
Accede soltanto all’archivio paginato del chiamante; conflitto 409 e proprietà
404. Il backend calcola i confini dai record, commette prima il manifest atomico
(versione+1), poi scollega i file. Un commit fallito conserva tutti i record.
La conversione di una chat legacy esistente è possibile anche con cronologia
disattivata, per consentirne la cancellazione; non abilita nuovi salvataggi.
Gli allegati sono rimossi soltanto quando nessun’altra chat/versione li usa.
Un cleanup allegati fallito è segnalato come pending senza annullare il commit.

Con cronologia disattivata si eliminano dal server soltanto record già salvati;
nuovo testo privato non viene archiviato per consentire la rimozione. Per uno
scambio solo locale, `POST /api/chats/{id}/detach` commette soltanto il flag di
contesto, con ownership/versione. Le chat nuove salvate dopo una cancellazione
locale nascono con `contextEdited=true`. Nessun dato privato viene inviato
automaticamente mentre la cronologia è disattivata.

Il manifest registra `contextEdited=true`, conservato ai successivi salvataggi.
Per questa chat il client costruisce i futuri prompt dai record rimasti anziché
riusare un `previousRun` che potrebbe contenere lo scambio eliminato. Il vecchio
run/job backend non è modificato: segue la sua retention esistente. Altre
versioni conservano la propria cronologia. Non si dichiara cancellazione globale
né ripresa della generazione. I risultati tool storici restano inerti.

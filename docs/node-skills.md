# Skill del nodo

Le sette guide preconfezionate (`charts`, `code`, `data-analysis`, `documents`,
`web`, `project-memory`, `project-files`) non sono più skill del prodotto e non
sono distribuite come asset. Le loro regole operative sono distillate in
`NodeInstructions.HARNESS`, il system prompt di sistema impostato dall'app:
identità e onestà sui tool, ricerca web con citazioni, runtime di codice
effettivi e limiti, analisi CSV/dati, documenti estratti come testo, blocchi
chart/diagram validi, file di progetto e memoria `AGENTS.md`.

Restano le skill create dall'utente, dal master o dal modello: nel prompt entra
soltanto un indice di nomi e descrizioni per le guide visibili; il testo completo
si legge con `skills.read` quando il turno lo offre. Le skill non concedono
permessi. Le vecchie copie personalizzate delle guide rimosse non sono più
elencate come guide preconfezionate; i record locali restano soggetti a
cancellazione/erase esistenti e non vengono promossi a istruzioni di sistema.

La guida preconfezionata `skill-creator` e la sua licenza associata erano già
state rimosse dalla distribuzione. `skills.create` resta disponibile secondo la
policy del master: creare una guida non installa runtime e non autorizza
strumenti. Le guide esterne con licenza non libera non sono incluse.

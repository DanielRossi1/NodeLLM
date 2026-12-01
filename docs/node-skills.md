# Skill del nodo

Il modello consulta le guide con `skills.read`; nel prompt entra soltanto un
indice di nomi e descrizioni. Sorgenti in `node-skills/skills/`, ordine in
`index.txt`; gli asset dell’APK non sono serviti via HTTP.

Le guide incluse sono `charts`, `code`, `data-analysis`, `documents`, `web`,
`project-memory` e `project-files`. Descrivono soltanto le capacità effettive:
QuickJS, MicroPython senza librerie esterne, documenti preparati come testo,
file di progetto e artefatti visuali. Le guide non concedono permessi.

La guida preconfezionata `skill-creator` e la sua licenza associata sono rimosse
insieme dal pacchetto; il loro materiale originale resta nell’archivio interno,
non nella distribuzione. `create_skill` resta disponibile secondo la policy
master: creare una guida non installa runtime e non autorizza strumenti.
Le guide esterne con licenza non libera non sono incluse.

# Permessi e isolamento: proposta

Aggiornato il 13 ottobre 2026. Le policy di questo documento descrivono anche
funzioni future. Stato del codice e test: [verification](verification.md).
Completamento di broker, gestione utenti e sandbox: [verification](verification.md).

Il primo broker esegue JavaScript in un servizio Android isolato e ricerca web
con provider configurato. Controlli e limiti effettivi sono in [tools.md](tools.md):
idoneità dallo scope inference, decisione master per tool, approvazione monouso
vincolata a run e argomenti, ownership, revoca e lane limitata separata dal modello.
Le richieste dei client si approvano da Amministrazione → Configurazione → Strumenti sul telefono.

## Identità e accesso

- Un master, accessibile localmente sul telefono; nessuna API amministrativa remota
  nella prima versione proposta.
- User con sessioni, conversazioni, lavori, file e quote indipendenti.
- Client esterni identificati da chiavi revocabili, associate a un utente.
- Chiavi con scope, scadenza opzionale e limiti; priorità decisa dal master.
- Verifica di proprietà delle risorse a ogni lettura, download e cancellazione.
- Credenziali mai in prompt, output strumenti o log ordinari.
- Nessun accesso API anonimo. HTTPS, autenticazione utente e rifiuto delle API
  master verificati sul telefono. Storage privato dei digest implementato;
  persistenza completa tra riavvii ancora da verificare sul target.

Access permission riguarda chi può usare endpoint, modelli, conversazioni,
artefatti, file e impostazioni. Nascondere una schermata non applica un permesso:
il controllo deve esistere nel servizio applicativo.

## Tool permission

Ogni invocazione considera utente, client, conversazione, strumento, operazione,
argomenti, risorse e destinazioni. Policy iniziale deny-by-default.

Decisioni: allow, deny, ask. Il master configura la policy massima. Un user può
approvare soltanto operazioni ammesse dalla policy massima e sulle proprie risorse.
Le impostazioni amministrative restano del master.

| Capacità | Granularità proposta |
| --- | --- |
| Ricerca web/immagini | Provider, query, budget, egress |
| Fetch URL | Schema, dominio/IP, redirect, byte, timeout |
| Esecuzione codice | Linguaggio, librerie, CPU/RAM/tempo/output |
| File | Risorsa, lettura/scrittura, quota, durata conservazione |
| MCP | Server, tool, operazione e risorse interessate |
| Skills | Provenienza, versione e capacità richieste |
| Provider remoto | Destinazione e categorie di dati esportabili |

L'autorizzazione effettiva è l'intersezione dei permessi dell'utente, della chiave
API, della conversazione e della policy del tool. Ogni deny prevale.
Una skill installata non ottiene automaticamente le capacità che richiede.
Le annotazioni MCP descrivono il tool ma non ne provano la sicurezza.

Il modello propone una chiamata; il broker valida lo schema, applica i limiti,
controlla la policy e soltanto dopo esegue. Contenuti web, media e risultati MCP
non possono modificare i permessi o il ruolo dell'utente.

## Approvazioni e revoche

- Approvazione legata a tool, argomenti immutabili, risorse e scadenza.
- UI mostra dati inviati, destinazione ed effetti dell'operazione.
- Opzioni proposte: una volta o per sessione, entro i limiti del master.
- Richieste API in attesa hanno un ID lavoro; nessuna esecuzione silenziosa.
- Revoca controllata immediatamente prima dell'esecuzione e ai confini dei passaggi.
- Operazioni già completate non sono annullabili con una revoca.
- Audit con attore, decisione, policy/versione, tool e risultato; payload sensibili
  esclusi per impostazione iniziale.

## Sandbox

La sandbox è un confine separato dal processo che possiede modelli, segreti,
rete e dati utente. Il runtime esatto dipende da OS e linguaggi richiesti.
Non considerare sicuro un semplice subprocess, una directory temporanea o eval.

- Nessun accesso ambientale a filesystem privato, credenziali o rete.
- Input/output mediante interfaccia stretta e copie/file esplicitamente concessi.
- Limiti esterni al codice per tempo, memoria, processi e dimensioni output.
- Terminazione recuperabile di loop infiniti e crash.
- File temporanei isolati per lavoro e pulizia alla chiusura.
- Accesso di rete, se necessario, mediato dal broker e dalla stessa policy.
- Dipendenze incluse/versionate; niente installazione arbitraria implicita.
- Test di escape, separazione utenti, esaurimento risorse e assenza di segreti.

La scelta fra runtime limitato, processo Android isolato o esecuzione remota deve
essere verificata prima di abilitare codice non fidato. Una shell generale o
Python con pacchetti nativi richiede una valutazione distinta da JavaScript/WASM.

## Limiti ancora aperti

Il core implementa scope, proprietà dei lavori, separazione master native/HTTP,
revoca delle chiavi e policy tool; questi controlli hanno test su host.
L'app Android è sempre il master, per istruzione dell'utente: non richiede uno
sblocco applicativo e non esiste una finestra amministrativa a tempo (il
sorgente non contiene né l'una né l'altra, verificato il 23 novembre). Android
implementa HTTPS e storage privato dei digest. HTTPS e separazione delle API
master hanno uno smoke test sul dispositivo; la persistenza completa degli
adapter resta da verificare.

Restano aperti identità master applicativa distinta, recovery, UI di revoca e
scope, scadenza delle chiavi, broker pubblico delle approvazioni, audit e
isolamento esecutivo della sandbox. I record di approvazione sono ancora oggetti
interni: non esiste consumo una tantum né esecuzione di tool collegata alla chat.
La presenza della policy non certifica la sicurezza di strumenti ancora assenti.

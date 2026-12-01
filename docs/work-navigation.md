# Work: gerarchia e navigazione

Richiesta15 ottobre: rendere Work più accessibile e distinguere modalità,
progetto e conversazione. Le capacità dichiarate seguono gli strumenti
e gli ambienti effettivamente implementati in NodeLLM.

## Piano, prima dell'implementazione

Palette mantenuta: fondo #eff4f1, superficie #fffdf6, testo #173330,
accento #00645b; dark #111e20 e #8addcb. Node Display per titoli,
sistema per comandi/testi, monospace nell'editor. Nessuna nuova dipendenza.

```
☰  Work ⌄                                    modello
   Chat / Work (menu della modalità)

drawer: progetti       progetto selezionato       ⋯
                      Conversations | Files
                      conversazioni / editor

conversazione:         progetto          Files
                      messaggi
                      composer
```

Work iniziale centrato: breve invito, New project e progetti esistenti.
Progetto aperto: titolo a sinistra, menu secondario, conversazioni per prime.
Files esplicito apre albero/editor; su mobile albero richiudibile, Save/Run
prima dell'area codice. Conversazione mantiene il nome progetto e accesso Files.
Header compatto senza due grandi pulsanti in competizione con il modello.
Focus visibile, controlli44px, niente scroll orizzontale a320px.

Revisione contro il brief: scartato un dashboard con card decorative e un
editor sempre aperto. La gerarchia serve il lavoro conversazionale del nodo,
con i file accessibili quando necessari. Il drawer rimane a sinistra e il
selettore in alto come richiesto; nessuna nuova pagina nella barra principale.
Nessun cambiamento ai dati persistenti, alle sandbox o alle approvazioni.

## Decisioni dell'utente (15 ottobre, 23:46) e implementazione

1. Interruttore segmentato `[ Chat | Work ]` sempre visibile in alto, al posto del titolo
   pagina e del menu "Work ⌄" (prima "Chat" e "Chat ⌄" comparivano affiancati).
2. Aprendo un progetto: barra `← Progetto  Files ⋯`, elenco delle conversazioni e composer
   pronto. Scrivere dalla pagina del progetto avvia una nuova conversazione del progetto;
   il titolo nella barra riporta alla pagina del progetto, `Files` apre/chiude l'editor,
   `←` torna all'elenco dei progetti. Rimossi le schede Conversations/Files, "New conversation"
   e "Back to chat", che duplicavano questi comandi.

## Verifiche (15 ottobre 23:51–00:05)

- Guasto del primo APK `a8040afd…`: `work-layout.js` non registrato in `WebAssets.kt` → 404 e app
  vuota. Regressione `tools/asset_import_checks.mjs` (import, CSS, font e moduli senza rotta),
  rossa prima della correzione e verde dopo.
- Host `check.sh` exit 0 (109 gruppi), build/lint 0 errori/7 warning noti. APK `04212ab4…`
  installato (evidenze locali non distribuite).
- Telefono: `device-smoke.py --ui` PASS; `work-ui-smoke.py` PASS (320/390/1024, chiaro/scuro,
  interruttore in alto, composer sulla pagina del progetto, editor/Run 42/Apply/409);
  invio reale dalla pagina del progetto: conversazione salvata nel progetto, risposta "OK".
  Firefox LAN `lan-smoke.py` PASS, Work client incluso. Profilo, modelli, progetti e numero di
  chat uguali prima e dopo; fixture eliminate. Prove DOM, nessun nuovo MotionEvent.

## Prova con tocchi reali (16 ottobre 00:08–00:20)

`tools/work-touch-smoke.py`: veri `adb input tap/text`, coordinate dal DOM e da un tocco di
taratura. Su APK `04212ab4…` 13 passi PASS (evidenze locali non distribuite): interruttore, drawer
progetti, nuovo progetto da tastiera, invio reale dal progetto (risposta "OK"), riapertura,
file nuovo/Save/Run 42 con approvazione, Files avanti/indietro, ←, eliminazione dal menu ⋯ con
conferma di sistema, ritorno alla cronologia Chat. Difetti trovati e corretti in APK `31b707ef…`:
- dopo "Run file" approvazione e risultato restavano sotto l'editor, fuori schermo → portati in
  vista a ogni cambio di stato (regressione in `work_run_checks.mjs`, rossa senza correzione);
- progetto eliminato da un'altra sessione → pagina morta "Project or file unavailable" senza
  barra; ora si torna all'elenco con un avviso (`work-context.forget`, test host e passo touch);
- file nuovo mai toccato chiedeva "Discard unsaved file changes?" (`work_editor_checks.mjs`);
- albero dei file rinominato "All files" (prima "Files", come il pulsante della barra).
Su `31b707ef…`: check.sh, build/lint, device-smoke `--ui` e work-ui-smoke PASS. La nuova prova
touch completa **non** è stata ripetuta: l'utente stava usando l'app (risposta in corso in un
suo progetto); i suoi dati sono stati verificati intatti. Resta aperto: le conferme usano il
dialogo di sistema del WebView ("La pagina all'indirizzo … indica:").

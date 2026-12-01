# Models: essenziali e azioni rapide

Aggiornamento successivo: Hugging Face ora è una sezione sempre aperta, con
stime e ombreggiatura automatica; il piano storico sotto è superato su questo
punto. Chat/Work e contratto corrente in [work-projects.md](work-projects.md).

Richiesta15 ottobre2026: comandi per caricare/importare in primo piano,
informazioni essenziali subito e dettagli aperti toccando il modello.

## Piano e revisione

Palette esistente: fondo #eff4f1, superficie #fffdf6, testo #173330,
petrolio #00645b, dark #111e20 e #8addcb. Bricolage per titoli, sistema
per comandi e misure. Allineamento a sinistra, nessuna nuova animazione.

```
Import file   Find models
Loaded model / nome / stato / formato e contesto
Model settings   Unload from memory
> Model details

Local models
> Nome / dimensione / quantizzazione / Loaded        Load
  [espansione: preset, stima RAM, fonte, checksum, Delete]
> Altro modello                                    Load

> Download from Hugging Face
Download in corso (sempre visibile)
```

Revisione del brief: evitare mosaici di schede decorative e comandi ripetuti.
Un elenco compatto, attivo per primo; ogni nome è un summary con indicatore.
Load è un pulsante separato dal summary: caricare non apre/chiude dettagli e
aprire dettagli non carica. Model settings porta al preset dell’attivo senza
creare un secondo editor. Import e ricerca sono azioni globali uniche.

Master può caricare/configurare; client vede solo riepilogo e dettagli read-only.
Capacità GGUF distinte da runtime testuale, errori operativi sempre visibili.
Ricerca chiusa all’ingresso; Find models apre e mette il focus sulla query.
Download/progresso rimane fuori dall’espansione, per poterlo controllare.
Preset e preferenze preservati; nessun nuovo load automatico o download di prova.

Verifica intermedia: il nome ID esposto dalle capabilities non è l’ID del
registro locale. Corretto Model settings per usare `library.active`; la prova
WebView copre il collegamento con MiniCPM5 reale senza scritture.

## Validazione finale

`build/models-layout/report.json`, `final.json`: host mirato, build/lint/firme/
allineamento, asset esatti e target PASS.150 asset,14so identiche al precedente
8037b47e. WebView320/390/1024 light/dark, scorciatoie/preset/espansioni stabili
sul polling, fixture azioni separata senza mutazioni reali PASS. Firefox157
LAN read-only e chat reale PASS; window rect clamp500px per le richieste320/390,
1200px desktop, registrato separatamente dai veri320/390 WebView.
Backup privato attuale e confronto finale profilo/modello/preset/hash esatti
conformi, tema ripristinato, client/dati/browser fixture rimossi e coda inattiva.
Screenshot390dark,320light, preset320 e desktop rivisti: Load rimane distinto
dall’espansione, nessun overflow; preset a una colonna sui telefoni più stretti.
Nessuna nuova prova fisica MotionEvent o baseline numerica ricatturata.

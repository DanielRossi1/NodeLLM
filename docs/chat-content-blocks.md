# Blocchi della risposta nella chat

Richiesta diretta17 ottobre: distinguere prosa, codice, LaTeX e gli altri contenuti.
Resta la palette minerale/petrolio e la tipografia esistente: testo normale fuori
riquadro, monospace nei sorgenti, intestazione con linguaggio e pulsante Copy.
Non si deduce un linguaggio dal contenuto e non si esegue codice per formattarlo.

- Prosa: paragrafi, titoli, enfasi e codice inline Markdown.
- Codice fenced: nome del linguaggio, evidenziazione lessicale locale, sorgente
  scorrevole da tastiera/touch, Copy esatto. È colorazione conservativa, non parser
  completo, compilatore o dichiarazione di un runtime eseguibile nell'app.
- LaTeX/TeX/math fenced: sorgente letterale in codeblock identificato LaTeX;
  comandi colorati, nessun rendering KaTeX automatico del sorgente nel blocco.
- Formule delimitate fuori dal codice: KaTeX locale come da math.md, display in
  un proprio riquadro, inline nella prosa. Sorgente conservato e limiti invariati.
- JSON/JSONC/YAML/CSV: blocchi dati identificati, senza parsing o esecuzione implicita.
- Tabelle/citazioni/liste: presentazione Markdown propria. Grafici e diagrammi
  mantengono SVG interattivo e Save/Share espliciti. HTML resta sorgente con preview
  isolata avviabile soltanto dall'utente.

Il renderer usa solo nodi e textContent, mai innerHTML per la colorazione.
Nomi non riconosciuti restano testo; oltre65536 caratteri o8000 token lessicali
si conserva il testo residuo senza evidenziazione. Il limite generale Markdown
128000 caratteri resta invariato. Nessuna libreria/CDN o nuova licenza aggiunta.
Copia, archivio, contesto e payload originali non cambiano. Nessuna migrazione
chat e nessun permesso aggiunto. Le etichette UI restano inglesi.

ResponseFormatting aggiunge convenzioni brevi al NativePrompt condiviso fra
conteggio e generazione: prosa fuori dai fence, codice/dati nei rispettivi fence,
LaTeX sorgente distinto da formula. Prompt salvato e preferenze non sono riscritti;
i template a sistema fisso mantengono il loro contratto. La capacità del modello
di seguire le istruzioni non si deduce da una fixture del renderer.

Regressioni content_block/rendering/math/chart/diagram e suite host completa;
Firefox reale320/1024 light/dark, copia esatta tramite handler, colorazione con
contrasto misurato>=4.5, KaTeX reale e grafico ancora interattivo nel dossier
build/content-blocks/. Primo browser runner aveva selettori errati: failure
conservato, corretto nella sola fixture. Un mock DOM chart/diagram mancava dataset,
aggiunto al mock senza workaround nel prodotto. Build/target distinti nel report.

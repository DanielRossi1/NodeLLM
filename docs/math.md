# Formule nella chat

Approvazione esplicita dell'utente del14 ottobre2026. KaTeX0.19.0 locale,
Codice MIT e font SIL OFL1.1 con avvisi originali estratti dai TTF e testo
ufficiale inclusi. Distribuzione npm fissata e verificata con integrità SHA-512 del registry.
Provenienza/hash in `.tools/katex/manifest.json`, licenza nell'APK e tutti i
font referenziati dal CSS inclusi. Nessun CDN o servizio di rendering remoto.

Riferimenti primari consultati: [browser](https://katex.org/docs/browser),
[opzioni](https://katex.org/docs/options), [sicurezza](https://katex.org/docs/security).
Sorgente vendor non modificato; gli adapter del progetto restano moduli piccoli.

## Comportamento

Risposte e dettagli del ragionamento supportano `$x$`, `\(x\)`, `$$x$$` e
blocchi `\[ ... \]` o `$$ ... $$` su più righe. Codice inline/fenced resta
letterale. La ricerca dei delimitatori non attraversa backtick; valute come
`$5 e $6` non vengono interpretate come una formula. Un delimitatore ancora
incompleto nello streaming resta leggibile fino alla chiusura.

KaTeX produce HTML e MathML; il testo originale resta nell'archivio, nel
contesto e nella copia della risposta. Nessuna conversione del documento o
compilazione TeX completa: si applica il sottoinsieme supportato da KaTeX.
Formule larghe scorrono nel proprio contenitore; tema chiaro/scuro ereditato.

## Confini

`trust:false`, macro nuove per ogni espressione, `maxExpand:200`, `maxSize:8`.
Limiti per rendering Markdown:32 formule,4096 unità UTF-16 per espressione e
16384 unità UTF-16 matematiche complessive. Risposta e sezioni del ragionamento
hanno render/budget separati. Scanner display limitato a128 righe/8192
caratteri; il renderer generale conserva il proprio limite di128000 caratteri.

Comandi HTML/URL/immagini non ricevono fiducia. Formula non valida, espansione
ciclica, renderer assente o limite superato: testo TeX originale inerte,
con spiegazione al passaggio. Errori del parser non vengono inseriti come HTML
né registrati con sorgente sensibile. Policy CSP invariata, font/script CSS
solo locali. Nessun permesso nuovo per modello, strumenti o client.

## Verifiche

`build/math-render/`: host completo PASS (KaTeX reale nel test parser), build/lint
PASS,130 asset conformi e14 librerie native byte-identiche alla build ricerca;
firma v2 e allineamento16KiB PASS. Baseline numerica mai ricatturata.
Telefono SM-A528B Android17/SDK37: device/report PASS, zero errori JS,8080
stabile; native/report PASS per frazioni/matrice/MathML/font locali, fallback
HTML/macro, codice e valute, viewport, persistenza/riapertura, due temi e
chiusura dei delimitatori nello streaming, nessuna violazione CSP.
Il fixture di rendering è dichiarato come tale, non come risposta generata.
APK finale31f5979f…f938 aggiunge avviso LENGTH e licenza OFL; native-final e
Firefox157 LAN PASS anche per avviso fuori dalla risposta, nessuna violazione
CSP e font locali. Ricerca/prompt e403 privilegi nuovamente PASS in LAN.
Il device generale e la generazione reale erano sul primo4fee5af7;14 so e
motore KaTeX/parser TeX/font invariati, finale verificato miratamente e installato.

Job reale Limite: T0/seed42/max1024 finisceLENGTH senza formula finale (report
model-limited conservato). Con defaultT0.6/topP.95/seed42/max2048 il job finisce
ancoraLENGTH e restituisce formule inline a,b renderizzate; nessun54/soluzione
completa. PASS del solo trasporto/rendering, **non** della correttezza matematica.
Screenshot model/answer.png ispezionato; testo incompleto conservato letterale.
Nessun cambio di modello/preset, profili ripristinati e chat fixture eliminate.

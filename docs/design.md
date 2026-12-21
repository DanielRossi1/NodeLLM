# Identità visiva NodeLLM

Vista attività richiesta il15 ottobre: [piano e contratto](client-activity-plan.md).
Modale unico in Profile → General, calendario sopra e due colonne sotto, stack
mobile. Mantiene la palette e i font locali; il calendario è il solo elemento
caratteristico. Dati misurati, valori accessibili in tabella, niente finti contatori.

Revisione 13 ottobre: una console personale per un nodo fisico, con una chat
semplice e cinque sole destinazioni. La skill locale
La revisione mantiene una palette e una gerarchia tipografica coerenti;
la guida di lavoro interna non fa parte della distribuzione.

| Ruolo | Light | Dark |
| --- | --- | --- |
| Fondo minerale | `#eff4f1` | `#111e20` |
| Superficie | `#fffdf6` | `#192a2c` |
| Testo | `#173330` | `#eef3e8` |
| Azione petrolio | `#00645b` | `#8addcb` |
| Rame | `#984321` | `#f0b28e` |
| Lime | `#485b1b` | `#d2e58d` |

Bricolage Grotesque per i titoli, font di sistema per messaggi e controlli.
Font locale, licenza SIL OFL in `web/fonts/bricolage-OFL.txt`.
[Provenienza Google Fonts](https://github.com/google/fonts/tree/main/ofl/bricolagegrotesque).
SHA-256: `413e7357809ddd12fd80a96a8a396de0e401638d4acd3cb3e37532f0472ac682`.

## Piano e revisione contro il brief

Allineamento a sinistra. Il drawer della cronologia è l'unico movimento
caratteristico e risponde all'apertura dell'utente. Il composer resta in basso,
le impostazioni della chat si raccolgono nel +. Nessun hero, badge tecnico o
pulsante di configurazione nella conversazione. Tipografia e separatori danno
ordine alle misure e alla libreria, evitando schede decorative ripetute.

```
Chat                             Stato
☰  Chat       Modello            Risorse | Coda
                                 Misure / richieste espandibili
Messaggi
                                 Modelli
                                 Attivo e input dal GGUF
+ [Scrivi...]               ↑     Locali / ricerca Hugging Face

Chat Stato Modelli Admin Profilo  Profilo
                                 Generali / Personalizzazione
☰ apre da sinistra la cronologia  Controlli dati / Account
pressione lunga: Archivia Elimina
```

Confronto con il brief: eliminati la sidebar fissa, la pagina Attività, i link
sparsi alle impostazioni e la console strumenti separata. Una sola pagina
Amministrazione raccoglie client/chiavi e configurazione del nodo. Una sola
pagina Profilo contiene identità e preferenze. Thinking effort e approvazioni
sono slider distinti nel +; le skills non hanno un toggle nella chat.

Il master trova Risorse/Coda e Amministrazione sul telefono; i client vedono
Chat, Modelli in sola lettura e Profilo. La pagina Modelli riserva import,
caricamento e download al master. Le capacità dichiarate dal GGUF sono
separate dall'effettivo supporto del runtime testuale.

Focus visibile, comandi di almeno 44 px, reduced motion, drawer con gestione
focus e stato inert. Il tema aggiorna anche le barre della sola finestra Android.
Le prove visive sono salvate in `build/restructure/device/` dopo la build.

Revisione 14 ottobre: sampling e prompt si raccolgono nel preset espandibile
della scheda Modelli, senza ripetere il motore in Amministrazione. Stime RAM
mostrano unità, contesto e limiti della formula. Markdown e thinking mantengono
la tipografia della chat; i dettagli ripiegabili e il pulsante Copia del codice
compaiono soltanto nei messaggi che li richiedono. Nessuna decorazione aggiunta.
Screenshot della sola app e client LAN mobile/desktop in `build/continuation/`.


## Lingua principale (15 ottobre2026)

Testi di interfaccia e accessibilità in inglese, inclusi stati e notifiche.
Conservare nomi, chat e istruzioni dell’utente nella lingua originale.
Date e numeri in inglese, fuso del dispositivo; contratto in
[english-interface.md](english-interface.md). Nessun selettore lingua aggiunto.


Login client: una sola checkbox “Remember this device” (opt-in) e uscita in
Profile → Account. Nessun duplicato nelle impostazioni master. Chiavi dei
client distinte dalla chiave del provider Brave Search; [contratto](browser-access.md).

## Status per hardware (15 ottobre)

Richiesta esplicita: [piano e revisione](status-hardware.md). Batteria con icona
e Celsius in un quadrato rame; CPU con matrice di core quadrati petrolio,
frequenze leggibili e percentuale app distinta. RAM/storage come barre e valori,
altri sensori espandibili, servizio sotto. Allineamento a sinistra; batteria
accanto alla CPU sul desktop, compatta sopra sul telefono. Non tutte le misure
diventano schede identiche. Nessuna heatmap o soglia di temperatura inventata.

Revisione dalle immagini: eliminato “Current clock” ripetuto per ogni core,
allineata la misura App CPU con la matrice e aggiunta freccia ai sensori.
Le barre mostrano la quantità libera nominata nell’etichetta, senza soglie
di allarme arbitrarie.320px usa tre colonne,390px quattro; light/dark e dati
non disponibili verificati sulla WebView. Screenshot in build/status-hardware/ui.

## Icone navigazione (15 ottobre)

Piano: palette minerale/petrolio esistente (#eff4f1, #fffdf6, #173330,
#00645b, dark #111e20/#8addcb), Bricolage per titoli e sistema per etichette.
Barra centrata: `[fumetto Chat] [attività Status] [livelli Models]
[cursori Administration] [persona Profile]`. SVG originali24px, tratto1.8,
angoli arrotondati, currentColor; testo sempre visibile e icone decorative.
Revisione del brief: sostituiti simboli geometrici ambigui con oggetti leggibili
legati alla destinazione, senza nuova palette, dipendenze o animazioni.

Critica dopo implementazione: screenshot WebView320light e390dark rivisti;
icone distinguibili, nessun simbolo dipendente dal font, etichette leggibili.
SVG decorativi esclusi dal nome accessibile; pulsanti almeno44px, colore attivo
coerente con il tema. Test e screenshot: `build/navigation-icons/`.

## Models essenziale ed espandibile (15 ottobre)

[Piano e contratto](models-layout.md): toolbar import/ricerca, riepilogo attivo
e comandi rapidi, libreria con attivo per primo e Load fuori dal summary.
Preset, memoria e provenienza in espansione; ricerca Hub chiusa all’ingresso,
progresso download visibile. Client solo lettura. Stessa palette, nessuna
nuova dipendenza o duplicazione dell’editor.

## Work e Hugging Face (15 ottobre)

[Contratto](work-projects.md): HF è una sezione aperta, modelli insufficienti
con fondo soft/ombra interna calcolata e testo leggibile; fit positivo normale,
ignoto distinto. Chat/Work nella testata, drawer progetti in Work. Albero file
a sinistra dell’editor sul desktop, sopra sui telefoni; conversazioni legate
al progetto, Run/Save/Apply separati. Stessa palette, nessuna dipendenza UI.

## Temi (24 novembre 2026)

Profile → General → Appearance mostra otto schede con anteprima reale: ogni scheda usa i token del proprio tema.
Scelta immediata, tastiera (pulsanti con `aria-pressed`), annuncio in una regione `role=status`.

| Tema | Tipo | Carattere |
| --- | --- | --- |
| System | segue il sistema | Light o Dark secondo `prefers-color-scheme`, stesso blocco di Dark |
| Light | chiaro | Minerale e petrolio, invariato |
| Dark | scuro | Petrolio notturno, invariato |
| Midnight | scuro | Blu profondo e nero, contrasto alto |
| Forest | scuro | Verdi boschivi su fondo quasi nero |
| Sand | chiaro | Carta calda, rame e oliva |
| Ocean | chiaro | Teal e ciano luminosi |
| High contrast | chiaro | Testo nero su bianco, bordi grigi scuri, contrasto WCAG AAA |

Compatibilità: i valori salvati `light`, `dark` e `system` restano validi; valori sconosciuti tornano a System.
Il tema non ha più un tasto nell'intestazione: si sceglie in Profilo → General → Appearance. Il tema è salvato nel browser
o nell'app (`nodellm-theme`), quindi vale per questo dispositivo, non per l'account.

Intestazione della chat (17/12/2026): a destra il tasto REC del hands-free. Inattivo è un anello rosso (`--rec`); attivo è un punto
rosso pieno che lampeggia (ciclo 1,4 s). Con `prefers-reduced-motion: reduce` il punto resta fermo e pieno. Il tasto compare solo nella
pagina Chat, non nel composer. Il colore `--rec` è definito in tutti gli otto temi con contrasto ≥ 3:1 su sfondo e pannello.

### Token

Ogni tema definisce lo stesso insieme di 36 token. File: `web/palette.css` (Light, Dark, System) e
`web/themes.css` (gli altri temi). I componenti usano solo token: nessun colore letterale in CSS o JS,
salvo le eccezioni elencate sotto.

| Gruppo | Token |
| --- | --- |
| Superfici e testo | `bg`, `panel`, `soft`, `text`, `muted`, `line` |
| Azione e accento | `accent`, `accent-soft`, `on-accent`, `focus`, `selection`, `selection-text` |
| Stati e codice | `green`, `copper`, `copper-soft`, `lime`, `lime-soft`, `error`, `amber`, `avatar`, `avatar-bg` |
| Formule | `math-ink` (KaTeX, con il corpo del testo) |
| Ombre e velature | `shadow`, `backdrop`, `menu-backdrop`, `menu-shadow`, `inset-shadow` |
| Anteprime | `preview-canvas` (fondo dell'HTML anteprima, sempre bianco) |
| Grafici | `series-0` … `series-7` |

Uso: `copper`/`lime`/`green`/`amber` colorano la sintassi del codice; `copper-soft` e `accent-soft` i fondi del diff;
`focus` il contorno di tastiera; `selection` la selezione del testo; `scrollbar-color` usa `line` e `soft`.

Valori principali (colori e rapporti misurati dai file sorgente):

| Tema | bg | panel | soft | text | muted | accent | copper | lime | green | line |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Light | `#eff4f1` | `#fffdf6` | `#e7eeea` | `#173330` | `#526963` | `#00645b` | `#984321` | `#485b1b` | `#226644` | `#cedbd4` |
| Dark | `#111e20` | `#192a2c` | `#223638` | `#eef3e8` | `#b0c3bd` | `#8addcb` | `#f0b28e` | `#d2e58d` | `#a0d7a3` | `#395253` |
| Midnight | `#060a16` | `#0d1529` | `#162140` | `#e9eefb` | `#aab7d6` | `#8ab8ff` | `#ffb48a` | `#d5e98f` | `#9be3b4` | `#34477a` |
| Forest | `#0a130e` | `#112018` | `#1a2e22` | `#e4f2e6` | `#a6c4ac` | `#8fdba0` | `#e9b58e` | `#d6ec8e` | `#a6eab0` | `#35553f` |
| Sand | `#f4ecdf` | `#fffaf1` | `#ece2d0` | `#35291c` | `#6a5a46` | `#8a4a14` | `#9b4a1d` | `#5a6a1e` | `#3d6a33` | `#d6c7ad` |
| Ocean | `#e6f4f5` | `#f8fdfd` | `#d7ecee` | `#0e3a40` | `#3f6a71` | `#00717b` | `#9a4b2e` | `#4d6a1c` | `#2a6a4c` | `#b5d6da` |
| High contrast | `#ffffff` | `#ffffff` | `#e9e9e9` | `#000000` | `#333333` | `#00337a` | `#7a2a00` | `#2d4200` | `#00501f` | `#6b6b6b` |

Rapporti WCAG (testo su superficie): Light 12.2 / 13.3 (text su bg / panel), muted su panel 5.8; Dark 15.1 / 13.2, 8.1;
Midnight 17.0 / 15.6, 9.0; Forest 16.3 / 14.6, 8.9; Sand 12.1 / 13.6, 6.4; Ocean 11.0 / 12.0, 5.8;
High contrast 21.0 / 21.0, 12.6. Tutti i 272 accoppiamenti testo/superficie superano 4.5:1, High contrast supera 7:1.

### Verifiche

- `tools/theme_tokens_checks.mjs`: ogni tema del picker ha il set completo di token, valori esadecimali validi,
  `color-scheme` coerente, System identico a Dark, contrasto per ogni tema (AA 4.5:1; AAA 7:1 per High contrast;
  focus 3:1) e nessun colore letterale in CSS o JS, salvo le eccezioni.
- `tools/theme_picker_checks.mjs`: scelta, applicazione immediata, persistenza e valori legacy.
- `tools/handsfree_rec_checks.mjs`: tasto REC nell'intestazione (non nel composer), nessun tasto di tema, nome Start/Stop, animazione e riduzione del movimento, contrasto di `--rec`.
- Prova visiva in host: pagina di anteprima con i CSS reali e il modulo del picker, schermate per tutti i temi.

Eccezioni: `qr-view.js` mantiene nero su bianco per la lettura dei QR; `mark.svg` è l'icona dell'app.

### Limiti

- Barre di stato e navigazione Android: nessuna modifica nativa. `PhoneAppearance` già riceve il colore `--panel`
  del tema attivo e ne deduce il colore delle icone; non è stata verificata sul telefono in questa passata.
- Grafici: i colori di serie nei temi chiari raggiungono solo 2.1–3.0:1 contro il pannello (misura non imposta
  come requisito; l'identità resta in legenda, lettura e tabella). Minimo per tema: Light 2.1, Sand 2.8, Ocean 2.4, Dark 3.0, Midnight 6.5, Forest 6.7, High contrast 6.0.
- I bordi (`line`) sono decorativi: 1.3–2.3:1 sui fondi, non 3:1; High contrast arriva a 5.3:1.
- Sincronizzazione del tema fra dispositivi non prevista: il tema resta locale al browser o all'app.

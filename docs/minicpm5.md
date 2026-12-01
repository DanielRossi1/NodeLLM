# MiniCPM 5 e prime ottimizzazioni CPU

Il modello scelto per le prove è il GGUF ufficiale OpenBMB MiniCPM5 2B Q4_K_M,
ritrovato nel telefono in `Download/Agora/Models` e copiato nel repository.
La copia è verificata contro i metadati LFS ufficiali. Il download della variante
1B è disponibile come alternativa; la scelta del modello attivo resta al master.

| Artefatto | Revision HF | Byte | SHA-256 |
| --- | --- | --- | --- |
| 2B Q4_K_M | `2079a22f3beaa4e306449978533478fe0522f4b3` | 1561318368 | `ec2d5801640099e97d8d7e8003ad4d81f336e757811f03a26173dddf386602fd` |
| 1B Q4_K_M | `3d55fac80935ae6456986ad2384b5cbcc4d6c948` | 688065920 | `81b64d05a23b17b34c475f42b3e72fbde62d4b92cc34541f7a8031d0752deafa` |

Fonti: [2B](https://huggingface.co/openbmb/MiniCPM5-2B-GGUF),
[1B](https://huggingface.co/openbmb/MiniCPM5-1B-GGUF). Licenza dichiarata Apache 2.0.
`build/models/minicpm5-{1b,2b}/manifest.json` registra provenienza e checksum;
`metadata.json` registra i descrittori GGUF, senza caricare i pesi.

Q4_K_M è una quantizzazione mista a blocchi di llama.cpp: il 2B contiene
253 tensori Q4_K, 43 Q6_K e 85 F32. Non significa che ogni peso abbia quattro bit.
Calibrazione/imatrix e relativa provenienza non sono stati verificati: non
attribuire al progetto una calibrazione o una valutazione della perdita di qualità.
Non sono necessari training o fine-tuning per caricare il GGUF; il progetto non
esegue nessuno dei due. L'architettura GGUF è llama, 42 blocchi e embedding 2048.
Il contesto di training dichiarato 131072 non equivale a un contesto validato
sul telefono; le prove iniziali usano 512 e la UI limita il motore a 8192.

## Correzione a monte: prompt e tokenizer

Il renderer semplificato di llama.cpp riconosce il formato ChatML ma non esegue
l'intero template. MiniCPM include esplicitamente `bos_token`, mentre il GGUF
2B ha `add_bos_token=false`: il vecchio percorso poteva omettere il token iniziale.
Inoltre il template rimuove il ragionamento dalle vecchie risposte assistant.

Ora viene compilato il solo interprete Jinja della revisione llama.cpp fissata,
con AST preparato al caricamento. Nessun client HTTP, subprocess o esecuzione
Python è incluso nell'app per renderizzare i prompt. Il renderer usa il template
GGUF, i token speciali effettivi del vocab e i flag del tokenizer; evita il doppio
BOS/EOS quando sono inseriti automaticamente. Le capacità tool non sono abilitate.
La modalità thinking del modello segue il default del template; `/no_think` nel
messaggio non è un controllo verificato per MiniCPM. Il testo thinking non viene
ancora separato nella UI. I campioni da 32 token sono prefissi, non risposte complete.

`bash tools/check-templates.sh` confronta 16 prompt UTF-8 con Jinja2 3.1.2:
BOS esplicito/automatico, Unicode, whitespace e conversazioni multiple. I fixture
hanno revision, licenza e SHA del template; il confronto è esatto sui byte del
prompt. Non sostituisce un confronto BF16/GGUF o una valutazione di qualità.

## Ipotesi e protocollo

Ipotesi: mantenere l'allocazione del contesto evita il costo di costruirla per
ogni richiesta. KV e metadati vengono cancellati all'ingresso e all'uscita,
anche per cancellazione o eccezione della callback. Il sampler resta per richiesta.
Il costo è memoria riservata finché il modello resta caricato: non è una riduzione
RAM garantita. Serializzazione del backend e singolo slot della coda restano attivi.

Baseline corretta: stesso modello/template, contesto e sampler, con
`REUSE_CONTEXT=OFF`. Variante: default `ON`. La baseline precedente al renderer
Jinja non viene usata per attribuire uno speedup. Il confronto non cambia pesi,
quantizzazione, operatori o modello. Il probe numerico confronta i logits F32
del primo prompt con lo stesso prompt dopo una richiesta diversa cancellata,
e riporta shape, range, max/mean absolute error, relative RMS e argmax.
Le ripetizioni greedy, gli errori di budget/callback e la cancellazione verificano
anche l'isolamento delle richieste. Questo non misura la qualità del modello.

Protocollo: batch di una conversazione, prompt sintetico fisso, contesto 512,
massimo 32 token, temperatura 0, top-p 0.9; configurazioni 2 e 4 thread, due warmup
e cinque campioni ciascuna. Metriche: tempo end-to-end, TTFT e throughput che
include il prefill; CPU del solo thread chiamante e heap nativo. VmHWM/VmRSS
sono dell'intero processo, comprendono gli smoke precedenti e non isolano il modello.

Target osservato: Samsung SM-A528B, arm64, sistema che riporta Android 17 / SDK 37,
MemTotal 5487748 KiB; alimentazione USB, nessuna modifica al power/clock mode.
Runtime llama.cpp `8bb3cf0d216a5ae48360179f2931daf284be4d01`, build Release,
NDK `30.0.16248370`, CPU, OpenMP disabilitato. Compiler Clang 21.0.0 (CMakeCXXCompiler.cmake).
La temperatura batteria ADB viene registrata separatamente dalle singole richieste.
Non sono state misurate frequenze effettive, consumo di potenza o utilizzo GPU/NPU.
TTFT comprende rendering/tokenizzazione, allocazione e prefill: i tempi di questi
stadi non sono ancora separati. CPU dei worker non è inclusa nella metrica del
thread chiamante. Cinque campioni non giustificano P90/P99 o stabilità prolungata.

Riproduzione (tutti i file restano nel repository):

```bash
REUSE_CONTEXT=OFF bash tools/build-android.sh assembleDebugAndroidTest lintDebug
# Conservare i due APK in build/benchmark-baseline/apk/ prima della build successiva.
python3 tools/device-smoke.py --ui --benchmark --apk-dir build/benchmark-baseline/apk \
  --model build/models/minicpm5-2b/MiniCPM5-2B-Q4_K_M.gguf --report-dir build/benchmark-baseline
bash tools/build-android.sh assembleDebugAndroidTest lintDebug
python3 tools/device-smoke.py --ui --benchmark \
  --model build/models/minicpm5-2b/MiniCPM5-2B-Q4_K_M.gguf --report-dir build/benchmark-reuse
```

Importazione nella chat: sul telefono aprire Impostazioni server, autenticare
il master e scegliere il GGUF già presente in Download. Il limite predefinito di
importazione ora è 2 GiB (configurabile internamente dal nodo), compatibile con
la dimensione del file 2B. Le prove usano un fixture privato distinto e non
modificano il modello selezionato o le credenziali master. Importazione UI e
ripristino produzione richiedono ancora verifica con l'autenticazione del master.
Failure mode da verificare: OOM durante sostituzione/caricamento, contesto oltre
budget, template non supportati, reasoning che consuma l'output, degrado di qualità
Q4, termiche/throttling e variazioni della memoria disponibile.

## Risultati iniziali sul target

Report reali: `build/benchmark-baseline/report.json` e
`build/benchmark-reuse/report.json`. Ogni riga riporta la mediana dei cinque
campioni, dopo due warmup; 32 token generati da 46 token di prompt.

| Thread | Baseline end-to-end | Riuso end-to-end | Baseline TTFT | Riuso TTFT |
| --- | --- | --- | --- | --- |
| 2 | 11428 ms | 11153 ms | 5970 ms | 5922 ms |
| 4 | 20860 ms | 9805 ms | 7407 ms | 4514 ms |

I campioni a 4 thread della baseline variano da 8781 a 20990 ms; con riuso da
9144 a 11100 ms. Il calo nominale del 53% della mediana non è una stima affidabile
dello speedup: altre attività sul telefono, temperatura (33.7 °C prima della
baseline, 36.2 °C dopo, 37.8 °C dopo la variante), scheduling e memoria sono
confondenti. Anche il calo del 2.4% a 2 thread è piccolo e richiede repliche AB/BA.
Il default thread non è cambiato sulla base di questo campione.

Il probe numerico della variante confronta `[130560]` valori F32; range di
entrambi `[-9.030807, 30.163576]`, errore assoluto massimo e medio `0`, errore RMS
relativo `0`, argmax invariato. I prefissi greedy del benchmark sono identici
fra le varianti e fra richieste ripetute, dopo cancellazione e dopo errori.
Non è una valutazione di task accuracy né un confronto con pesi BF16.

Il riuso conserva il workspace: heap nativo post-richiesta a 2 thread circa
321 MB nella variante, contro circa 49 MB nei primi quattro campioni della
baseline. Non rappresenta la RAM totale dei pesi, che include mmap. Il picco RSS
dell'intero processo è 2952520 KiB nella baseline e 2362536 KiB nella variante;
sequenze di test e stato del dispositivo differiscono, quindi non attribuire
questa differenza a un risparmio RAM isolato. La variante include anche il probe
numerico e ulteriori screenshot delle pagine prima della misura.

Verificati anche JSON/SSE HTTPS, usage reale, Unicode, cancellazione, isolamento
dopo errore di callback/budget e pagine nella WebView visibile. Il servizio non
ha ricevuto una selezione del modello di produzione attraverso i test.

### Thinking effort personale

La preferenza NodeLLM `auto/low/medium/high` è applicata al prompt per ogni utente,
anche alle richieste API. È una richiesta qualitativa di deliberazione, non una
promessa di limite sui token di reasoning. Non è stata misurata la qualità dei
quattro livelli. La documentazione ufficiale distingue il modello 1B No-think
dal percorso Think del 2B: [deployment Transformers](https://github.com/OpenBMB/MiniCPM/blob/main/docs/deployment/transformers.md).
Non si deduce dal selettore UI che un modello implementi tutti i livelli nativi.

# Python nella sandbox

Autorizzazione diretta dell'utente del 14 ottobre 2026: aggiungere MicroPython.
Stato target e limiti verificati nel registro di verifica non distribuito; la compilazione non equivale a
una sandbox validata sul telefono.

Sorgente ufficiale MIT v1.29.0, commit
`0fd6c573ea815774668bbb16b8e197c8822368b2`, in `.tools/micropython`;
manifest `.tools/micropython-manifest.json`. Licenza nel bundle web.
[Riferimento embed ufficiale fissato](https://github.com/micropython/micropython/tree/0fd6c573ea815774668bbb16b8e197c8822368b2/ports/embed).

- Port embed configurato esplicitamente: compiler/interpreter e GC, interi MPZ,
  float double, stringhe Unicode, bytearray, liste/set e sintassi di base.
- Import da filesystem, VFS/open, sys/io, FFI/uctypes, thread e tutti gli emitter
  nativi/assembly dell'utente disabilitati. Nessuna NumPy, PyTorch o libreria desktop.
- Heap Python 16 MiB (non RSS totale), stack controllato 256 KiB, source 32 KiB,
  output massimo 16 KiB inclusa la diagnosi. Si riserva spazio all'errore.
- Deadline monotona 2 s ai branch/return della VM; uscita C non intercettabile
  da try/except Python. Operazioni native interne possono attendere il watchdog
  esterno: il client Android ha un limite totale di 7 s e sgancia il servizio.
- Lo stesso servizio Android con UID isolato esegue JavaScript e Python in serie.
  Ogni invocazione inizializza/deinizializza la VM e libera l'heap; non condivide
  handle, modelli, documenti, segreti o moduli host. Cancellazione/recovery testati.

Endpoint locale del broker: `code.run` con `language: python` (nome precedente
`python.execute`, argomento stringa `code`). Moduli compilati: math, cmath, json,
re, collections, random, struct, binascii, heapq e io.StringIO; nessun os, sys,
time, file o rete. Il runtime Lua e SQL è descritto in [tools.md](tools.md).
Policy iniziale ASK, immutabilità degli argomenti e approvazioni del nodo.
Il toggle unico Codice espone gli schemi JavaScript e Python effettivamente
consentiti; il modello sceglie il linguaggio. Non cambia i permessi in base al prompt.
Le API compatibili dichiarate testuali non diventano implicitamente API tool esterne.

## Riproduzione

```
bash tools/check-micropython.sh
bash tools/check.sh
bash tools/build-android.sh assembleDebugAndroidTest lintDebug
python3 tools/device-smoke.py --ui --rolling --numerical --python-tools
```

Generati e toolchain restano in `build/` e `.tools/`. Il validator host verifica
core, Unicode, import/file negati, timeout anche catturando BaseException,
heap/output e VM successiva pulita. Il target aggiunge UID/permission reali,
recursione, cancellazione, approvazioni e il ciclo modello→Python→risposta.
Non si dichiarano supporto Python completo, performance o isolamento OS sul
solo risultato del validator host.

## File del progetto negli import

Una esecuzione di un file di progetto (`code.run` con `path`) porta nella sandbox
i soli file del progetto con la stessa estensione del linguaggio (massimo 128
file e 256 KiB in UTF-8; oltre il limite la run è rifiutata con un messaggio
che indica come ridurre). `import utils` cerca `utils.py` nella cartella del
file eseguito, poi nella radice del progetto; `pkg.sub` cerca `pkg/sub.py` o
`pkg/__init__.py`. Ogni modulo gira una sola volta nel proprio spazio globale.
I nomi che non corrispondono a file del progetto restano l'import integrato
(math, json, re, ...). Nessun accesso al file system dell'host.
Prove host: `native/python-host-test.c` (nove casi di import, errori, pacchetti).
Codice cambiato: `native/python-modules.c`, `native/sandbox-modules.h`.
Telefono: non verificato in questa prova.

## Errori di import con nome

Il telefono ha riportato solo `ImportError: module not found` per
`import pytest` (MicroPython, con la segnalazione TERSE del livello MINIMUM).
`native/python-config/mpconfigport.h` usa ora `MICROPY_ERROR_REPORTING_NORMAL`:
il messaggio nomina il modulo (`no module named 'pytest'`). Anche il caso di un
pacchetto di progetto senza padre (`import pkg.sub` senza `pkg`) nomina il padre
in `native/python-modules.c`. Il modulo `pytest` è ora integrato (vedi la sezione successiva);
`unittest` è integrato (vedi la sezione successiva).
Prove host: `native/python-host-test.c` (casi import, pacchetti); `CodeRunReportChecks`.
Telefono: non verificato in questa prova.

## Test in stile pytest

Un file di progetto il cui nome corrisponde a `test_*.py` o `*_test.py` (solo per i
percorsi Work; il codice in linea non è un file) esegue, dopo il modulo, ogni funzione
di primo livello con nome `test_*`, in ordine alfabetico (MicroPython non espone
l'ordine di definizione). Una riga per test: `PASSED test_x`, `FAILED test_x: Tipo: messaggio`
o `SKIPPED test_x: motivo`, poi `N passed, M failed` (con `, K skipped` se presenti).
Uscita 1 se un test fallisce. Il modulo può disattivare l'esecuzione con `__test_mode__ = False`.
La riga dell'asserzione non è disponibile: MicroPython non espone il sorgente nelle eccezioni.
Il modulo `pytest` integrato (solo nella sandbox) offre `raises(tipo, match=...)`,
`approx(x, rel=, abs=)`, `fail(msg)`, `skip(msg)`; `mark.parametrize` dà errore esplicito.
Un `pytest.py` di progetto ha la precedenza per `import`, ma il runner usa sempre quello integrato.
Codice: `native/python-pytest-source.h`, `native/python-test-mode.c`, `native/python-modules.c`.
Prove host: `native/python-host-test.c` (casi test-file, raises, approx, skip, parametrize, `__test_mode__`).
Dimensione: il sorgente incorporato è circa 3,1 KB; oggetti x86 di host: `python-modules.o` 6745 B,
`python-test-mode.o` 405 B. Il delta della `.so` Android non è misurato in questa prova.
Telefono: non verificato in questa prova.

## Test in stile unittest

`import unittest` è un modulo integrato (solo nella sandbox): `TestCase` con `setUp`/`tearDown`,
metodi `assertEqual`, `assertNotEqual`, `assertTrue`, `assertFalse`, `assertIs`, `assertIsNot`,
`assertIsNone`, `assertIsNotNone`, `assertIn`, `assertNotIn`, `assertIsInstance`, `assertAlmostEqual`
(`places`, `delta`), `assertRaises` (chiamata e context manager), `assertGreater`/`Less` (+ `Equal`),
`fail`, `skipTest`, e `unittest.skip`/`skipIf`. Nei file `test_*.py` o `*_test.py` ogni metodo `test*`
di ogni `TestCase` (anche ereditato) viene eseguito dal runner, insieme alle funzioni `test_*`, con lo
stesso report: `PASSED Classe.metodo`, `FAILED Classe.metodo (file:riga): riga -> Tipo: messaggio`,
`N passed, M failed`, uscita 1. In quei file `unittest.main()` non esegue nulla (niente doppia esecuzione).
Fuori dai file di test, `unittest.main()` esegue i `TestCase` del file d'ingresso, stampa lo stesso report
e termina con `SystemExit(1)` se qualcosa fallisce (senza traceback; il codice d'uscita è 1).
Dichiarazione: l'uscita 0 è il ritorno normale e non chiama `sys.exit`, che non esiste nella sandbox.
Codice: `native/python-unittest.c`, `native/python-unittest-case-source.h`,
`native/python-unittest-runner-source.h`; il runner condiviso sta in `native/python-pytest-source.h`.
Prove host: `native/python-host-test.c` (casi `tests/test_ok.py`, `test_bad.py`, `test_float.py`,
`test_raise.py`, `test_skip.py`, `test_mixed.py`, `test_inherit.py`, `test_once.py`, `main.py`).
Limiti: nessun `dir()` né `inspect` in MicroPython, quindi i metodi si leggono da `__dict__`; decoratori
di classe, `subTest`, `assertRaisesRegex` e `addCleanup` non sono implementati.
Telefono: prova A di Work con unittest, esecuzione nella sandbox con exit 0 in circa 2 minuti.
esecuzione PASS, ma il modello ha cambiato l'asserzione del test per farla
passare. L'esito della sandbox non dimostra quindi che il codice sia corretto.

## prove unittest sul telefono e pulizia del nlr

- Telefono (Qwen3.5-2B, [TEL]): la prova A di Work con unittest termina con esecuzione PASS in quattro prove: 75 s (exit 0), 138 s, 124 s e, con 6 test superati, circa 146 s di passi. L'esito conferma l'esecuzione, non la correttezza del codice: il modello può modificare i test.
- dopo un'interruzione durante l'import di un progetto, il callback di salto non locale
  (nlr jump-callback) di MicroPython viene ripulito. Il codice non è stato provato separatamente sul telefono.

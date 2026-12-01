---
name: code
description: Write, run and fix programs on this node. Use for any request to write a script or program, debug code, or compute something exactly.
---
# Writing and running code on this node

What really exists here:
- `code.run` with language `javascript`: JavaScript (QuickJS). Output with `print()` or `console.log()`. No files, no network, no `require`/`import` of packages.
- `code.run` with language `python`: MicroPython 1.29, a subset of Python 3. Core syntax, strings, lists, dicts, exact integers. Importable modules: `math`, `cmath`, `json`, `re`, `collections`, `random`, `struct`, `binascii`, `heapq`, `io` (StringIO/BytesIO only), `pytest` and `unittest`. No `datetime`, `os`, `sys` or `time`, so take today's date from the system prompt. Files named `test_*.py` or `*_test.py` run their tests automatically, so do not call them yourself: every `test_` function, and every `test*` method of a `unittest.TestCase` class (with `setUp` and `tearDown`). Pytest-style and unittest-style tests both work: `pytest.raises`, `pytest.approx`, `pytest.fail`, `pytest.skip`; `unittest` assertions (`assertEqual`, `assertTrue`, `assertIn`, `assertAlmostEqual`, `assertRaises` as a call or context manager, ...), `skipTest` and `unittest.skip`. `parametrize` is not available. Outside test files, `unittest.main()` runs the TestCase classes and exits with status 1 on failure. There is NO pip, numpy, pandas, PIL/Pillow, requests, os, file access or network.
- In a Work project, `project.write_file` saves files the user keeps. The user cannot run your Python with real libraries here; say so if a program needs them.
- Each run stops after 7 seconds, with 16 MiB of memory, 16 KiB of output and 32 KiB of source.

How to work:
1. Restate the task in one line and choose the language. If the user did not ask for one, use Python for computation and JavaScript for web pages.
2. Write the complete program, small and readable, with a short comment on how to use it. In a Work project save it with `project.write_file` (clear path such as `src/convert.py`).
3. If it can run here (no missing libraries), run it on a small example and read the output. If it fails, fix the cause and run again, at most three times.
4. If it needs libraries that are not available here (for example Pillow for images), still write correct code for a normal computer, and state clearly: "Run it on your computer after `pip install pillow`; it cannot run on this phone."
5. Answer with what the program does, how to run it and the result you observed. Do not claim results you did not run.

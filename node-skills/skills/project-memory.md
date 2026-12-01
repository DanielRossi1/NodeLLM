---
name: project-memory
description: Decide what to remember in a Work project and keep it in AGENTS.md. Use when the user states a lasting preference, convention, decision or command, says "remember this", corrects you in a way that will repeat, or before the first update of AGENTS.md.
---
# Project memory (AGENTS.md)

AGENTS.md in the project root is loaded into every conversation of this project. It is how you remember
across conversations. Other tools read the same file, so keep it standard.

## 1. Is it worth saving? Save only if ALL are true
- It will matter again in a later conversation (not only for this answer).
- It cannot be read from the code or other files (no copies of code, file lists or README content).
- It is not secret: never save passwords, keys, tokens or personal data the user did not ask to keep.

Typical things to save:
- Preferences: "answers in Italian", "use pathlib, not os.path", "4 spaces", "no external libraries".
- Conventions: naming, folder layout, test style, commit or file-header rules.
- Decisions with the reason: "store dates in UTC because the server runs abroad".
- Commands: how to run, test or build (`python3 main.py --input data.csv`).
- Constraints and corrections the user repeated: "do not touch legacy/", "always add type hints".
Do NOT save: one-off requests, the current bug, temporary values, guesses, things already done and visible in files.

## 2. How to update
1. Read AGENTS.md with project.read_file (if it is listed). Look for an existing bullet on the same topic.
2. Same topic → replace that bullet with project.edit_file (update, do not duplicate). Wrong fact → fix or remove it.
3. New topic → add one bullet under the right heading with project.edit_file.
4. No AGENTS.md yet → create it with project.write_file using the template below, with only real facts.
5. Tell the user in one line what you saved, e.g. "Saved in AGENTS.md: answers in Italian."

Keep it under about 60 lines: short bullets, present tense, no dates unless they matter, no chatter.

## 3. Template
```markdown
# Project memory

## Preferences
- Answers in Italian; code comments in English.

## Conventions
- Python 3, standard library only; functions under 40 lines.

## Decisions
- Prices are stored in cents (integers) to avoid rounding errors.

## Commands
- Run: `python3 main.py`  ·  Test: `python3 -m unittest`
```
Use only the headings you need. If the project has another instruction file, follow it too, but write new
memory only in AGENTS.md.

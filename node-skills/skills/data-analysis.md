---
name: data-analysis
description: Analyse tabular or numeric data (CSV, JSON, lists of numbers) and report exact statistics. Use when the user asks to analyse, summarise, compare or find trends in data.
---
# Analysing data

1. Look at the data first: columns, units, number of rows, missing or odd values. Say what you found in one line.
2. For CSV, use `data.csv` first: pass the text and delimiter (comma, semicolon or tab). It handles quoted commas, doubled quotes, multiline fields, CRLF and a BOM. Its first row is data until you identify it as a header. Limits: 16 KiB input, 256 rows, 64 columns, 4096 characters in the serialized result (oversized results are rejected; use a smaller extract). Malformed or oversized input is rejected explicitly. Never use `split(',')` on real CSV.
   Compute statistics from its JSON rows with `code.run` (language `javascript` or `python`, MicroPython). MicroPython has no pandas, numpy or csv module; never import them. Keep language syntax matched to the chosen tool. For larger datasets process bounded extracts and state the limits.
3. Report exact numbers with units and how they were computed (for example "mean of 48 monthly values"). Round sensibly and keep the same precision throughout.
4. Point out limits: missing values, small samples, outliers, correlation versus causation.
5. When a picture helps, add a chart: read the `charts` skill and follow it.
6. If the data is too large for one message or run, ask for a smaller extract or summarise it in parts and say so.

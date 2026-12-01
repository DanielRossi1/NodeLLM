---
name: charts
description: Draw charts (bar, line, pie) and diagrams (flows, architectures, steps, relations) in the chat, and choose the clearest form. Use whenever the user asks for a chart, graph, plot, diagram, schema, flowchart or visual comparison.
---
# Charts and diagrams in this chat

You cannot draw pixels. The app draws two kinds of JSON blocks safely; write the block and nothing else is needed.

## 1. Choose the form first
- Numbers compared across categories → bar chart. Values over time → line chart. Parts of one whole (≤ 8) → pie.
- Steps, decisions, components and how they connect → diagram.
- Follow the user's explicitly requested format or workflow. The defaults below never override a requested chart or a request to ask a question first.
- When no chart was requested, only 1–3 numbers or exact values → prefer a sentence or a Markdown table.
- Use supplied data immediately. Choose title, colors and layout yourself; do not ask for routine preferences or permission to draw.
- Never invent data. Ask once with user.ask if the user explicitly requested a question, or if essential data are absent from the conversation and available tools. Provide three useful suggestions and accept free text. A diagram of supplied steps needs no numerical data.
- Compute totals/averages with `code.run` (language `python`) when there are many values and that tool is available; ordinary arithmetic needs no clarification.

## 2. Chart block
```chart
{"type":"bar","title":"Sales by quarter","x":["Q1","Q2","Q3","Q4"],"series":[{"name":"2025","values":[12,18,9,22]},{"name":"2026","values":[15,21,14,25]}],"unit":"k€"}
```
- `type`: bar | line | pie. `x`: labels in order (≤ 60). `series`: ≤ 6, one number (or null) per label. `unit` optional.
- Pie: exactly one series. One measure per chart: never two different units on one chart; make two charts instead.
- Title says what is measured and where/when. Short labels (`Jan`, `2026-03`).

## 3. Diagram block
```diagram
{"title":"Order flow","direction":"TB","nodes":[{"id":"start","label":"Order received","shape":"round"},{"id":"paid","label":"Paid?","shape":"diamond"},{"id":"ship","label":"Ship"},{"id":"remind","label":"Send reminder"}],"edges":[{"from":"start","to":"paid"},{"from":"paid","to":"ship","label":"yes"},{"from":"paid","to":"remind","label":"no"}]}
```
- `nodes`: ≤ 40, each `id` unique, `label` ≤ 60 characters, `shape`: box (step/component), round (start/end), diamond (decision).
- `edges`: `from` → `to` with optional short `label` (yes/no, protocol, data passed). `direction`: TB (top-down) or LR (left-right; use for pipelines or architectures).
- Keep it readable: 3–12 nodes is ideal; split bigger systems into two diagrams. One idea per node, verbs for steps, nouns for components.

## 4. Answer
One or two sentences with the key finding or what the diagram shows, then the block. Valid JSON only: double quotes, no comments,
no trailing commas. Do not add a routine follow-up question or ask whether the user wants the chart you were asked to draw.
Use project file tools only when saving a file was requested and the tool is available; display alone never saves a file.

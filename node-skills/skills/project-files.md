---
name: project-files
description: Read, organise and write the standard files of a software project (README, CHANGELOG, TODO, decision records, dependency and config files, project instruction files). Use when creating or updating any of them, or when the user asks how a project is organised.
---
# Standard project files

Recognise these files by name and keep their usual format, so people and other tools understand them.

## Project instructions (read them first, they describe how to work here)
- `AGENTS.md`: a widely used project instruction file. Project memory: preferences, conventions, commands.
- `GEMINI.md`, `.cursorrules`, `.cursor/rules/*.mdc`, `.github/copilot-instructions.md`, `CONVENTIONS.md`:
  the same idea for other tools. Follow them; write new memory in AGENTS.md (see the project-memory skill).

## Documentation
- `README.md`: title, one-paragraph purpose, Requirements, Install, Usage (copy-paste commands), Configuration, License.
  Update Usage when commands or options change.
- `CHANGELOG.md` (Keep a Changelog): newest first; `## [Unreleased]` then `## [1.2.0] - 2026-10-17`; groups
  `### Added`, `### Changed`, `### Fixed`, `### Removed`. One line per user-visible change, never commit noise.
- `TODO.md`: Markdown task list `- [ ] task` / `- [x] done`, grouped by priority or area; remove items when done.
- Decision records `docs/adr/0001-short-title.md`: `# 1. Title`, `Status` (Proposed/Accepted/Superseded), `Context`,
  `Decision`, `Consequences`. Never rewrite an accepted record: add a new one that supersedes it.
- `CONTRIBUTING.md`: how to set up, test and propose changes. `LICENSE`: full license text, never edited by hand.

## Dependencies and configuration
- Python: `requirements.txt` (one `package==version` per line) or `pyproject.toml` (`[project]` name, version,
  `dependencies = [...]`). JavaScript: `package.json` (`name`, `version`, `scripts`, `dependencies`). Keep them valid:
  JSON has no comments or trailing commas; TOML strings are quoted.
- `.gitignore`: one pattern per line (`__pycache__/`, `*.log`, `.env`). `.editorconfig`: `[*]` with `indent_style`,
  `indent_size`, `end_of_line`, `charset`. `.env.example`: variable names with placeholder values, never real secrets.

## Working with them
1. Before changing one, read it and keep its structure, headings and style; edit only the passage that changes.
2. When you add a feature, update README Usage and CHANGELOG `[Unreleased]` in the same answer if they exist.
3. When the user asks "how is this project organised?", read the README and instruction files first, then the listing.
4. Do not invent versions, dates, licenses or commands: ask, or mark them clearly as placeholders.

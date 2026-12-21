# Search titles and saved messages

Authorized remaining chat-modern/P1 criterion. One search field in the history
drawer; titles filter immediately on the device. Queries with at least two
normalized characters additionally search message text on the authenticated
backend after220ms debounce. Literal Unicode NFKD/accent-insensitive matching,
not a regex or semantic/RAG index. Recent and Archived are separate scopes.

Search the displayed latest version of each family, matching the existing
history drawer. Hidden older branches, profile instructions, IDs, attachment
contents and tool metadata are not searched. User/assistant/tool/error text is
searchable; a hit opens the normal conversation, without a new run or automatic
jump to its matching row. No extra menu or navigation page.

POST /api/chats/search accepts only query, archived and an optional cursor.
Every request is owner-scoped. The cursor binds normalized query, owner, filter
and ordered metadata snapshot. Renames/updates/deletes/version changes invalidate
it with409 SEARCH_CHANGED; no transparent retry that might combine snapshots.
The endpoint reads up to four archive pages (64 records, at most2MiB row data)
per request and returns only matching chat IDs plus the next cursor and progress.
It also reads the bounded metadata list (at most 6000 records, see chat-moderna.md); legacy list storage
can still include bodies internally. No full message bodies are returned to the
searching client, no persistent index/migration, and no writes/jobs/tool calls.

The UI merges incremental IDs with local title hits in recency order. Typing,
closing, filter/login changes invalidate older results and stop future batches;
an already executing bounded server batch is not interrupted. Errors retain
local title matches and show an actionable status. A finite large archive can
need multiple requests; no claim of constant-time search, infinite history,
textual lazy-loading of opened conversations or semantic retrieval.

Validation: core/API Unicode/literal matching, current-family/archive/history-off
scope, owner isolation, input types/cursor bounds/conflicts and no writes. UI
regressions cover debounce, batches, late results, close/identity and progress.
Target fixture uses80 short records with the sole body hit at the end, forcing
multiple backend search requests without GET row downloads while typing.
Native WebView and Firefox157 LAN PASS on23a7d7f2, installed APK hash verified.
Host/HTTP/build/lint/signatures/16KiB and145 source assets PASS,14 native libraries
unchanged from8c17ebcb. Profile/model/all presets and exact preset/library bytes
preserved against the verified backup; temporary chats/client/data/browser removed.
Screenshot drawer reviewed; DOM checks, no new MotionEvent validation. Evidence
in build/history-body/report.json/final.json; remaining project roadmap stays open.

## Incomplete saved metadata

With an incomplete metadata catalog, local title filtering remains available and the drawer discloses unreadable entries. Message-text search fails explicitly rather than returning a partial success. See [workspace integrity](workspace-integrity.md).

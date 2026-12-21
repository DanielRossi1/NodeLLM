# History export/import

Profile → Data controls contains the single export/import entry point. A version 1
JSON backup contains saved conversations, message/tool display records, all selected
versions, and linked Work projects with their text files. Choose all history, a
conversation family, or a single version by disabling **Include other versions**.
A Work project without an included conversation is outside this history backup.

Limits: 16 MiB UTF-8, 4096 messages across the backup, 100 conversations/versions per backup (the per-user limit is separate: 2000 chats),
2048 messages and 5 MiB per conversation. Existing Work limits apply: 32 projects,
64 files and 256 KiB per project, 32 KiB per file. Larger histories can be exported
as separate versions. Legacy automatic titles containing newlines remain exact.

Original attachment files are excluded. Their names and sizes survive as inert
notes labelled **File not included in backup**. No attachment ID, live job/run/tool
ID, permissions, API keys, profile, model or preset is imported. Incomplete outputs
become interrupted records; tool approval becomes unresolved. Imported file/message
text stays untrusted data and never submits a request, executes code or grants access.
Existing data is never overwritten. Each import creates new owner-private chat,
family and project IDs; internal links are remapped. Chat stays separate from Work.
History disabled blocks import without changing that preference. Existing archive,
context, version order and saved timestamps are preserved as display/history data.

The app uses Android Create/Open Document for JSON files; Firefox uses download
and file upload. Import previews counts before the explicit **Import copies** action.
Backups contain private conversation data as plaintext. SHA-256 checks transport
integrity; it does not make backup contents trusted or authenticate their author.

## Protocol and failure handling

Authenticated native/HTTPS endpoints; clients only access their own transfers:

| Method / path | Body or result |
| --- | --- |
| POST `/api/history/export` | `{}` for all, or `{chatId, versionOnly?: boolean}`; returns `{id, bytes, sha256, characters}` |
| GET `/api/history/transfers/{id}/chunks/{offset}` | `{text, next, done}`; offsets count UTF-16 code units |
| POST `/api/history/import` | `{bytes, sha256}`; creates an empty import buffer |
| POST `/api/history/transfers/{id}/chunks` | `{offset, text}`; exact offset and at most 6000 UTF-16 units; returns `{next}` |
| POST `/api/history/transfers/{id}/commit` | `{}`; validates checksum/format/quotas then returns receipt, counts and new IDs |
| DELETE `/api/history/transfers/{id}` | Releases the buffer; does not undo an already committed import |

One active transfer per owner, two buffers on the node, expiry after 10 minutes of
inactivity. Buffers are in memory: after process restart, restart the transfer.
Chunks stay within the unchanged 64 KiB request limit. UI history requests have a
120-second deadline. Closing/changing identity/cancelling stops subsequent chunks;
an already received commit can finish. After a lost commit reply, check history
before starting another import. Retrying commit on the same live transfer returns
the cached receipt; a new transfer intentionally creates another copy.

Full strict JSON/schema validation precedes writes: duplicate fields, unsupported
versions, excessive nesting, unsafe paths, invalid roles/types and unknown authority
fields are rejected. Error statuses distinguish bad format/checksum (400), foreign
or expired transfer (404), disabled history/busy/offset conflict (409), and aggregate
quota/body limits (413). Storage failures retain the journal and return 503.

Each new immutable record is covered by a private journal of generated IDs.
The committed journal marker is the import commit point. A failed/interrupted
staged import removes only its new records/projects before the owner's workspace
can be read after restart; committed imports are retained. Cleanup failures remain
retryable and fail closed. A corrupt journal is not silently discarded or repaired.
Workspace operations serialize per owner, so a client's copy does not hold the
master's normal workspace reads behind a global workspace lock. Export takes a
consistent owner snapshot; later changes are not mixed into it.

This covers transcript import recovery. Generation jobs remain in memory; no
inference continuation or external tool replay after process kill is implemented.
It is not a full backup of node configuration, models or original document files.

## Validation

Evidence and exact APK hashes are collected in `build/history-transfer/`.
Final status, cleanup and installation confirmation are kept outside this distribution, and
`build/history-transfer/final.json` PASS. Current installed APK:
`2b5755d34a1d90ae74a9d132cdc6e4cfb8269c4facdce459cd6b1c103d3ecef7`.
Native/Firefox UI and owner isolation passed on a8deb804; final compatibility
probe verifies multiline legacy titles and notes on 2b5755d3. The unchanged Android
SAF save/open implementation passed with a real UUID document on 83ee3231.
The idle restart test injects staged/committed journal fixtures before process kill;
it does not claim a power-loss test or inference recovery.
All63original workspace files and current profile/active selection/preset metadata
remain exact. Temporary keys, credentials, browser profiles and recorded SAF test
documents were removed. Fourteen commit fault points and concurrent owner checks
passed on the host. The 4096-record target copy passed; timings are single I/O
observations, not inference benchmarks. No numerical baseline was recaptured.
Earlier failed harness attempts are retained separately; they are not product PASS.


Admission correlation added16October: `admissionId/admissionKind` are operational
metadata. Exports strip them, imports reject them, and branch copies remove them.
They cannot reactivate generation or grants. Legacy/paged and portable-boundary
regressions: `AdmissionWorkspaceChecks` in `build/admission-recovery/check-final.log`.

## Incomplete saved metadata

If conversation metadata is unreadable, exports fail with503 `WORKSPACE_DAMAGED`; no successful partial backup is produced. Profile keeps export disabled while the catalog is incomplete. Only linked Work projects enter a backup. See [workspace integrity](workspace-integrity.md).

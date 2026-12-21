# Readable workspace entries and incomplete metadata

GET `/api/chats` returns `{chats, unreadable}`; GET `/api/projects` returns
`{projects, unreadable}`. Both lists belong only to the authenticated owner.
`unreadable` contains stored entry IDs whose individual metadata cannot be read.
Readable metadata remains sorted by update time. An empty readable array with
unreadable IDs is not an empty workspace. Existing clients may ignore the additive
field; updated clients must disclose it. An absent field from an older server is
accepted; an invalid field is an explicit client error, never a healthy status.

Individual stored JSON/schema errors may be isolated. Storage I/O, access failures,
unexpected errors and shared project-index corruption fail the request explicitly;
they are not converted into missing individual records. Metadata isolation does
not validate every paged message or project file payload. A later payload read can
still fail. No damaged bytes are removed, overwritten, repaired or quarantined.

Internal consumers use a complete-or-fail list by default. Deletion and exchange
removal require complete reference information before mutation so another unreadable
conversation cannot lose a shared attachment or family title. Family operations,
body search and complete history exports fail explicitly with503
`WORKSPACE_DAMAGED` when required metadata is incomplete. Activity retains its
existing503 `ACTIVITY_UNAVAILABLE` response. There is no successful partial export.
Exports include only Work projects linked by selected conversations; an unrelated
unreadable project does not itself make a history backup invalid.

The drawer, Work pages and Profile backups show persistent count notices. Available
chats can open even when the separate version-list request reports the known503
`WORKSPACE_DAMAGED` error; no versions are invented. Other errors remain visible.
Title filtering stays local; message-text search and destructive drawer actions
are unavailable with a known incomplete conversation catalog. Backup export stays
disabled until the chat catalog is readable; import retains existing account and
quota checks. A project notice does not unnecessarily disable unrelated exports.

Stored unreadable entries still count toward the per-user chat limit (2000) or32
projects. Independent new entries remain possible below those limits. At the
limit, or when a complete operation is needed, functionality can remain blocked.
There is currently no recovery action in the app. Recovery, quarantine, complete
storage durability, Android lifecycle and power-loss behavior remain separate work.
Simply moving a bad entry aside is insufficient: subsequent reference cleanup
must also preserve attachments and titles needed by every retained recovery copy.

Metadata isolation and reference safety are covered by host JVM fixtures and
local Firefox synthetic UI. The installed package passed a guarded device update,
normal startup and a separate personal-state preservation audit. That interval
contained no corrupt-metadata Android fixture or native model inference. These
checks do not establish universal recovery, storage durability or model quality.

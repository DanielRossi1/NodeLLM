# English as the primary app language

Requested on15 October2026. The native app and LAN interface use English for
navigation, forms, chat/history menus, tool approvals, model management,
client keys, profile settings, service notifications and first-party diagnostics.
The HTML language is `en`. Dates and numbers use English formatting while
keeping the viewing device timezone. No language picker or new dependency was added.

Saved conversations, names, instructions, prompts, model metadata and tool results
remain user/provider data. Their language is preserved. The default system prompt,
native prompt construction, document context and skill preamble are unchanged;
this change does not force model answers into English. Existing preferences are
not migrated. API paths, fields, state values and error codes remain stable.

## Language-independent quota errors

Translation exposed an existing dependency on the word `limite` when choosing
an attachment HTTP error. The store now reports typed `FILE_SIZE` or `STORAGE`
reasons. Oversized files keep413; exhausted user storage keeps507, with the same
`ATTACHMENT_QUOTA` code. Classification no longer depends on diagnostic wording.
`AttachmentQuotaChecks` covers both conditions and simultaneous limits; the
native channel also verifies413 without creating an attachment.

## Validation

Final APK: `build/english/apk/app-debug.apk`, SHA-256
`34db7b1cc52b5e74913c0f58935d80a5473379a590b8baba93007ebe1e848f80`.

- Host: complete suite in `build/english/check-verified.log`, including English
  markup/accessibility, dates with Italian host locale, unchanged Italian message
  contents, attachment413/507 and existing policy/history/streaming regressions.
- Build: `build-final.log`, lint0 errors/7 known warnings, signature v2 and16 KiB
  alignment.133 web assets match source; all14 native libraries match the previous
  fc22929c APK. No numerical baseline recaptured.
- Android: `native/report.json`, all five pages, profile sections, history,
  composer/tools and native413 PASS. Visible screenshots use the real WebView;
  controls are operated through DOM. This is not another physical-touch test.
- Profile, active model and all presets match a verified private pre-install
  backup. The harness performs no generation or profile writes.

LAN: `build/english/lan-final/browser/report.json` PASS for English navigation,
authenticated chat, client403, desktop/mobile, title search, rename, message
actions and KaTeX. Temporary client/key/data removed. Final preservation and
installed APK checksum are verified in `build/english/report.json`.
The temporary first install and its quota failure are not the validated final APK.

package nodellm.gateway

object WebAssets {
    val files = mapOf("/settings-ui.js" to "settings-ui.js", "/knowledge-ui.js" to "knowledge-ui.js", "/mcp-ui.js" to "mcp-ui.js", "/mcp-auto-approve.js" to "mcp-auto-approve.js",
        "/html-preview.js" to "html-preview.js", "/html-preview-policy.js" to "html-preview-policy.js", "/model-tools-ui.css" to "model-tools-ui.css", "/sandbox-frame.html" to "sandbox-frame.html",
        "/" to "index.html", "/index.html" to "index.html",
        "/qr-code.js" to "qr-code.js", "/qr-matrix.js" to "qr-matrix.js", "/qr-view.js" to "qr-view.js", "/key-handoff.js" to "key-handoff.js", "/connect-device.js" to "connect-device.js",
        "/styles.css" to "styles.css", "/palette.css" to "palette.css", "/fonts/bricolage.ttf" to "fonts/bricolage.ttf",
        "/skill-selection.js" to "skill-selection.js", "/skill-sheet.js" to "skill-sheet.js", "/skills-library.js" to "skills-library.js", "/skills-ui.css" to "skills-ui.css",
        "/licenses/llama.cpp.txt" to "licenses/llama.cpp.txt", "/licenses/whisper.cpp.txt" to "licenses/whisper.cpp.txt",
        "/licenses/silero-vad.txt" to "licenses/silero-vad.txt", "/licenses/sherpa-onnx.txt" to "licenses/sherpa-onnx.txt",
        "/licenses/onnxruntime.txt" to "licenses/onnxruntime.txt", "/licenses/onnxruntime-notices.txt" to "licenses/onnxruntime-notices.txt",
        "/licenses/supertonic-3.txt" to "licenses/supertonic-3.txt",
        "/licenses/quickjs.txt" to "licenses/quickjs.txt", "/tool-controls.js" to "tool-controls.js",
        "/licenses/micropython.txt" to "licenses/micropython.txt",
        "/license-notices.js" to "license-notices.js",
        "/licenses/bouncycastle.txt" to "licenses/bouncycastle.txt",
        "/licenses/gson.txt" to "licenses/gson.txt", "/licenses/pdfbox.txt" to "licenses/pdfbox.txt",
        "/licenses/pdfbox-NOTICE.txt" to "licenses/pdfbox-NOTICE.txt", "/licenses/kotlin.txt" to "licenses/kotlin.txt",
        "/licenses/kotlin-copyright.txt" to "licenses/kotlin-copyright.txt", "/licenses/kotlin-boost.txt" to "licenses/kotlin-boost.txt",
        "/licenses/nanohttpd.txt" to "licenses/nanohttpd.txt", "/licenses/opencl-headers.txt" to "licenses/opencl-headers.txt", "/licenses/nlohmann-json.txt" to "licenses/nlohmann-json.txt",
        "/model-cache.js" to "model-cache.js", "/model-kv-formats.js" to "model-kv-formats.js", "/model-runtime.js" to "model-runtime.js", "/chat-continue.js" to "chat-continue.js",
        "/conversation-session.js" to "conversation-session.js", "/tool-history.js" to "tool-history.js", "/tool-outcome.js" to "tool-outcome.js", "/tool-display.js" to "tool-display.js",
        "/admin-pages.js" to "admin-pages.js", "/admin-state.js" to "admin-state.js", "/admin-keys.js" to "admin-keys.js", "/admin-identity.js" to "admin-identity.js", "/attachment-upload.js" to "attachment-upload.js", "/prompt-library.js" to "prompt-library.js",
        "/activity.js" to "activity.js", "/activity-data.js" to "activity-data.js", "/activity-view.js" to "activity-view.js", "/activity.css" to "activity.css",
        "/personal-settings.js" to "personal-settings.js", "/chat-history.js" to "chat-history.js",
        "/workspace-integrity.js" to "workspace-integrity.js", "/workspace-integrity.css" to "workspace-integrity.css",
        "/chat-draft.js" to "chat-draft.js", "/request-state.js" to "request-state.js",
        "/chat-recovery.js" to "chat-recovery.js", "/chat-checkpoint.js" to "chat-checkpoint.js",
        "/chat-project-binding.js" to "chat-project-binding.js", "/chat-list-scope.js" to "chat-list-scope.js", "/save-limit.js" to "save-limit.js",
        "/licenses/libc++.txt" to "licenses/libc++.txt",
        "/chat-archive.js" to "chat-archive.js", "/chat-context.js" to "chat-context.js",
        "/message-blocks.js" to "message-blocks.js",
        "/message-code.js" to "message-code.js",
        "/visual-json.js" to "visual-json.js",
        "/visual-id.js" to "visual-id.js", "/visual-text.js" to "visual-text.js",
        "/message-link.js" to "message-link.js", "/message-budget.js" to "message-budget.js",
        "/message-reasoning.js" to "message-reasoning.js", "/message-tool.js" to "message-tool.js",
        "/tool-cards.css" to "tool-cards.css", "/message-time.js" to "message-time.js",
        "/diff-lines.js" to "diff-lines.js", "/diff-view.js" to "diff-view.js", "/tool-change.js" to "tool-change.js",
        "/tool-change-card.js" to "tool-change-card.js", "/tool-change-notes.js" to "tool-change-notes.js", "/tool-output.js" to "tool-output.js", "/code-run-card.js" to "code-run-card.js",
        "/message-timeline.js" to "message-timeline.js", "/message-window.js" to "message-window.js",
        "/message-hold.js" to "message-hold.js", "/chat-exchange.js" to "chat-exchange.js",
        "/composer-icons.js" to "composer-icons.js", "/composer-action.js" to "composer-action.js", "/dictation-ui.js" to "dictation-ui.js", "/dictation-controller.js" to "dictation-controller.js", "/dictation-machine.js" to "dictation-machine.js", "/dictation-transport.js" to "dictation-transport.js", "/dictation-errors.js" to "dictation-errors.js",
        "/message-actions.js" to "message-actions.js", "/speech-text.js" to "speech-text.js", "/speech-sentences.js" to "speech-sentences.js", "/speech-output.js" to "speech-output.js", "/node-voice.js" to "node-voice.js", "/speech-voice.js" to "speech-voice.js", "/speech-language.js" to "speech-language.js", "/speech-session.js" to "speech-session.js", "/speech-reader.js" to "speech-reader.js", "/voice-audio.js" to "voice-audio.js", "/voice-vad.js" to "voice-vad.js", "/voice-send.js" to "voice-send.js", "/voice-sse.js" to "voice-sse.js", "/voice-session.js" to "voice-session.js", "/voice-turns.js" to "voice-turns.js", "/voice-port.js" to "voice-port.js", "/voice-capture.js" to "voice-capture.js", "/voice-capture-worklet.js" to "voice-capture-worklet.js", "/handsfree.js" to "handsfree.js", "/handsfree-chat.js" to "handsfree-chat.js", "/handsfree-ui.js" to "handsfree-ui.js", "/handsfree.css" to "handsfree.css", "/chat-versions.js" to "chat-versions.js",
        "/chat-attachments.js" to "chat-attachments.js", "/attachment-view.js" to "attachment-view.js", "/attachment-image.js" to "attachment-image.js", "/image-capability.js" to "image-capability.js",
        "/theme.js" to "theme.js", "/theme-sync.js" to "theme-sync.js", "/theme-picker.js" to "theme-picker.js", "/themes.css" to "themes.css", "/theme-picker.css" to "theme-picker.css", "/workspace.css" to "workspace.css",
        "/workspace-pages.js" to "workspace-pages.js", "/fonts/bricolage-OFL.txt" to "fonts/bricolage-OFL.txt",
        "/remembered-access.js" to "remembered-access.js", "/app.js" to "app.js", "/api.js" to "api.js", "/image-generation.js" to "image-generation.js", "/image-chat.js" to "image-chat.js", "/image-run.js" to "image-run.js", "/image-params.js" to "image-params.js", "/image-back-to-text.js" to "image-back-to-text.js",
        "/chat-empty-state.js" to "chat-empty-state.js",
        "/native-bootstrap.js" to "native-bootstrap.js",
        "/work-ui.js" to "work-ui.js", "/work-context.js" to "work-context.js", "/work.css" to "work.css",
        "/file-viewer.js" to "file-viewer.js", "/message-chart.js" to "message-chart.js", "/message-diagram.js" to "message-diagram.js", "/message-export.js" to "message-export.js", "/visual-export.js" to "visual-export.js", "/chart.css" to "chart.css", "/work-run.js" to "work-run.js", "/work-files.js" to "work-files.js", "/deleted-files.js" to "deleted-files.js",
        "/file-editor.css" to "file-editor.css", "/code-languages.js" to "code-languages.js", "/code-markup.js" to "code-markup.js", "/code-tokenize.js" to "code-tokenize.js", "/code-keys.js" to "code-keys.js", "/code-view.js" to "code-view.js", "/code-find.js" to "code-find.js", "/file-kind.js" to "file-kind.js", "/file-tree.js" to "file-tree.js", "/file-rows.js" to "file-rows.js", "/file-actions.js" to "file-actions.js", "/file-operations.js" to "file-operations.js", "/file-history.js" to "file-history.js", "/file-viewer-bar.js" to "file-viewer-bar.js", "/sandbox-languages.js" to "sandbox-languages.js",
        "/work-layout.js" to "work-layout.js", "/project-menu.js" to "project-menu.js", "/project-archive.js" to "project-archive.js", "/ui-spacing.css" to "ui-spacing.css", "/user-question.js" to "user-question.js",
        "/dialog-open.js" to "dialog-open.js", "/confirm-dialog.js" to "confirm-dialog.js", "/deadline.js" to "deadline.js",
        "/navigation-icons.js" to "navigation-icons.js",
        "/model-fit.js" to "model-fit.js", "/model-kind.js" to "model-kind.js", "/search-reveal.js" to "search-reveal.js", "/model-speech.js" to "model-speech.js", "/model-tts.js" to "model-tts.js", "/model-library.js" to "model-library.js", "/model-context.js" to "model-context.js", "/model-threads.js" to "model-threads.js", "/checkbox-row.js" to "checkbox-row.js", "/toggle-switch.js" to "toggle-switch.js", "/toggle-switch.css" to "toggle-switch.css", "/models.css" to "models.css",
        "/model-download.js" to "model-download.js", "/queue-priority.js" to "queue-priority.js",
        "/history-search.js" to "history-search.js", "/chat-kind.js" to "chat-kind.js", "/chat-kind-view.js" to "chat-kind-view.js", "/history-kind.js" to "history-kind.js", "/history-title.js" to "history-title.js",
        "/history-body-search.js" to "history-body-search.js",
        "/history-transfer.js" to "history-transfer.js", "/history-transfer-ui.js" to "history-transfer-ui.js",
        "/chat-shell.css" to "chat-shell.css", "/history-drawer.js" to "history-drawer.js", "/menu-place.js" to "menu-place.js", "/history-hold.js" to "history-hold.js",
        "/status-page.js" to "status-page.js", "/administration.js" to "administration.js",
        "/status-hardware.js" to "status-hardware.js", "/status-hardware.css" to "status-hardware.css",
        "/model-preset.js" to "model-preset.js", "/model-variants.js" to "model-variants.js", "/model-vision.js" to "model-vision.js", "/model-memory.js" to "model-memory.js", "/model-hub-session.js" to "model-hub-session.js",
        "/models-page.js" to "models-page.js", "/skills-editor.js" to "skills-editor.js", "/node-skills-ui.js" to "node-skills-ui.js", "/tool-approvals.js" to "tool-approvals.js",
        "/views.js" to "views.js", "/mark.svg" to "mark.svg", "/chat.js" to "chat.js", "/message-markdown.js" to "message-markdown.js", "/message-renderer.js" to "message-renderer.js",
        "/job-session.js" to "job-session.js", "/poll-backoff.js" to "poll-backoff.js", "/admission.js" to "admission.js", "/chat-follow.js" to "chat-follow.js", "/waiting-model.js" to "waiting-model.js", "/conversation-output.js" to "conversation-output.js", "/message-reasoning-split.js" to "message-reasoning-split.js", "/node-state.js" to "node-state.js", "/back-navigation.js" to "back-navigation.js", "/keyboard-viewport.js" to "keyboard-viewport.js", "/message-timings.js" to "message-timings.js",
        "/native.js" to "native.js", "/node-settings.js" to "node-settings.js", "/inference-device.js" to "inference-device.js", "/node-settings-state.js" to "node-settings-state.js") + MathAssets.files
    val securityHeaders = mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff",
        "Referrer-Policy" to "no-referrer", "Content-Security-Policy" to
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' blob:; " +
            "connect-src 'self'; frame-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'")
    fun headersFor(path: String): Map<String, String> = if (path == SandboxAssets.path) SandboxAssets.headers else securityHeaders
    fun type(file: String): String = when (file.substringAfterLast('.')) {
        "html" -> "text/html"
        "css" -> "text/css"
        "js" -> "text/javascript"
        "svg" -> "image/svg+xml"
        "ttf" -> "font/ttf"
        "woff2" -> "font/woff2"
        "woff" -> "font/woff"
        "txt" -> "text/plain; charset=utf-8"
        else -> "application/octet-stream"
    }
}

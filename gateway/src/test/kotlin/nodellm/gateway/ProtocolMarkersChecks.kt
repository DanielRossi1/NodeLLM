package nodellm.gateway

/** Regression for prompt C: the answer ended with an orphan `</tool_call>`, which was shown as the final text. */
fun main() {
    val reconstructed = "Il file è stato creato con successo. Ora eseguirò il test per la funzione `media`.\n</tool_call>"
    check(UnparsedCall.mentions(reconstructed)) { "orphan closing tag must count as a broken call" }
    check(ProtocolMarkers.strip(reconstructed) == "Il file è stato creato con successo. Ora eseguirò il test per la funzione `media`.")
    check(UnparsedCall.mentions("<tool_call>\n<function=code.run>")) { "an opened call without a call is broken markup" }
    check(ProtocolMarkers.strip("Done.<|im_end|>") == "Done.")
    check(ProtocolMarkers.strip("Use this:\n```xml\n<function name=\"x\"></function>\n```\nDone.") == "Use this:\n```xml\n<function name=\"x\"></function>\n```\nDone.") { "fenced syntax is content" }
    check(ProtocolMarkers.strip("Il risultato è 42.") == "Il risultato è 42.")
    check(!UnparsedCall.mentions("Use this:\n```xml\n</function>\n```\nDone.")) { "fenced closing tag is not a broken call" }
    // Tool descriptions: a rename must reach project.move_file, and write_file must point to it.
    check("project.move_file" in ProjectWriteTool.schema.description) { "write_file must name project.move_file for renames" }
    check(listOf("rename", "rinomina", "sposta").all { it in ProjectMoveTool(UserWorkspace()).schema.description }) { "move_file must map rename words" }
    check(ProtocolMarkers.strip("Ora eseguo il test.</think>") == "Ora eseguo il test.") { "orphan reasoning closer" }
    check(ProtocolMarkers.strip("Fine.</parameter") == "Fine.") { "unfinished tag at the end" }
    check(ProtocolMarkers.strip("Usa `</parameter` qui.") == "Usa `</parameter` qui.") { "inline code keeps markup" }
    // Final visible answers (ReasoningText.answer feeds the no-tools path and the failed-run fallback): orphan tags never show.
    check(ReasoningText.answer("Fatto.\n</tool_call>") == "Fatto.") { "trailing orphan closing call tag" }
    check(ReasoningText.answer("<think>ragiono</think>Fatto.</tool_call>") == "Fatto.") { "orphan closing tag after reasoning" }
    check(ReasoningText.answer("Risposta <tool_call>") == "Risposta") { "orphan opening call tag" }
    check(ReasoningText.answer("Usa `</tool_call>` qui.") == "Usa `</tool_call>` qui.") { "inline code keeps the tag" }
    check(ProtocolMarkers.strip(ToolTurnText.split("Fatto.</function></tool_call>").first) == "Fatto.") { "parser text is clean once displayed" }
    println("Protocol marker checks passed: orphan tags are broken calls and never answer text; fences and descriptions hold")
}

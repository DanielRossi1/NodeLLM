package nodellm.gateway

import nodellm.core.ChatMessage

/** project.delete_file is offered only when the latest user turn asks to delete; the lexicon is Italian and English, whole words. */
fun main() {
    val tools = listOf("project.write_file", "project.read_file", "project.delete_file")
    fun offered(text: String) = ModelToolCatalog.forConversation(tools, listOf(ChatMessage("user", text)))
    check(ProjectDeleteRequest.asked(listOf(ChatMessage("user", "Elimina il file notes.md")))) { "Italian imperative" }
    check(ProjectDeleteRequest.asked(listOf(ChatMessage("user", "please delete docs/old.md")))) { "English imperative" }
    check(ProjectDeleteRequest.asked(listOf(ChatMessage("user", "cancellalo per favore")))) { "Italian clitic" }
    check(ProjectDeleteRequest.asked(listOf(ChatMessage("user", "remove that draft")))) { "English remove" }
    check(!ProjectDeleteRequest.asked(listOf(ChatMessage("user", "Crea un file notes.md")))) { "write is not delete" }
    check(!ProjectDeleteRequest.asked(listOf(ChatMessage("user", "Leggi il file deletion-plan.md")))) { "whole words only" }
    check(!ProjectDeleteRequest.asked(listOf(ChatMessage("user", "Elimina il draft"), ChatMessage("assistant", "Fatto."), ChatMessage("user", "Crea un file")))) { "only the latest user turn counts" }
    check(!ProjectDeleteRequest.asked(emptyList())) { "no messages, no request" }
    check(ProjectDeleteTool.NAME !in offered("Crea un file notes.md") && "project.write_file" in offered("Crea un file notes.md")) { "absent without a request" }
    check(ProjectDeleteTool.NAME in offered("delete the draft")) { "offered on request" }
    check(ProjectDeleteTool.NAME in ModelToolCatalog.DELETE_TOOLS && ModelToolCatalog.DELETE_TOOLS.size == 1) { "delete is the only gated tool" }
    println("Project delete request checks passed: Italian and English delete words, whole words, latest user turn only, the tool offered only on request")
}

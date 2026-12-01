package nodellm.gateway

/** Work conversations offer code.run and the project file listing without a composer toggle, only when the node has them available. */
fun main() {
    check(ConversationRoutes.workTools("project-1", setOf("code.run", "web.search")) == listOf("code.run")) { "Work offers code.run" }
    check(ConversationRoutes.workTools("project-1", setOf("code.run", ProjectListTool.NAME)) == listOf("code.run", ProjectListTool.NAME)) { "Work offers the listing" }
    check(ConversationRoutes.workTools("project-1", setOf("web.search")).isEmpty()) { "unavailable Work tools are not offered" }
    check(ConversationRoutes.workTools(null, setOf("code.run", ProjectListTool.NAME)).isEmpty()) { "chat adds no Work tools on its own" }
    println("Work code tool checks passed")
}

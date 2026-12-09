package nodellm.host

import nodellm.core.Decision
import nodellm.core.ToolPolicy
import nodellm.gateway.BuiltinSkills
import nodellm.gateway.ChatSkillStore
import nodellm.gateway.ModelSkills
import nodellm.gateway.OwnedRecords
import nodellm.gateway.PersonalProfile
import nodellm.gateway.SkillOverrides
import nodellm.gateway.SkillRoutes
import nodellm.gateway.ToolBroker
import nodellm.gateway.ToolDefinition
import nodellm.gateway.ToolExecution
import nodellm.gateway.ToolExecutor
import nodellm.gateway.UserWorkspace
import java.io.File
import java.nio.file.Path

/** Skills of the development workspace: packaged guides from node-skills and the same per-user stores the phone uses. */
internal object HostSkills {
    /** Offers skills.read to the model in this workspace (no other tools: the development server runs no inference). */
    fun broker(routes: SkillRoutes): ToolBroker = ToolBroker(ToolPolicy(mapOf(BuiltinSkills.NAME to Decision.ALLOW)), NoTools, { true }, skills = routes.builtin)

    private object NoTools : ToolExecutor {
        override fun definitions(): List<ToolDefinition> = emptyList()
        override fun execute(tool: String, arguments: Map<String, String>, cancelled: () -> Boolean): ToolExecution = error("No host tools")
    }

    fun routes(root: Path, workspace: UserWorkspace): SkillRoutes {
        val directory = root.resolve("build/skills-dev").toFile().apply { mkdirs() }
        val learned = ModelSkills(directory)
        val overrides = SkillOverrides(OwnedRecords(File(directory, "skill-overrides.json"), "skill copies", SkillOverrides.LIMITS))
        val chats = ChatSkillStore(OwnedRecords(File(directory, "chat-skills.json"), "chat skill selections", ChatSkillStore.LIMITS))
        val builtin = BuiltinSkills(learned, overrides) { name -> root.resolve("node-skills/$name").toFile().takeIf { it.isFile }?.readText() }
        return SkillRoutes(builtin, learned, overrides, chats,
            { identity, chat -> runCatching { workspace.chat(identity.userId, chat) != null }.getOrDefault(false) },
            { identity -> PersonalProfile.skillsOff(workspace.profile(identity.userId)) })
    }
}

package nodellm.android

import android.content.Context
import nodellm.gateway.BuiltinSkills
import nodellm.gateway.ChatSkillStore
import nodellm.gateway.ModelSkills
import nodellm.gateway.OwnedRecords
import nodellm.gateway.PersonalProfile
import nodellm.gateway.SkillOverrides
import nodellm.gateway.SkillRoutes
import nodellm.gateway.UserWorkspace
import java.io.File

/** Private stores of the skills feature: each user's copies of packaged guides and each chat's selection. Both fail closed. */
internal object NodeSkillStores {
    fun overrides(context: Context) = SkillOverrides(OwnedRecords(File(context.filesDir, "skill-overrides.json"), "skill copies", SkillOverrides.LIMITS))

    fun chats(context: Context) = ChatSkillStore(OwnedRecords(File(context.filesDir, "chat-skills.json"), "chat skill selections", ChatSkillStore.LIMITS))

    fun routes(builtin: BuiltinSkills, learned: ModelSkills, overrides: SkillOverrides, chats: ChatSkillStore, workspace: UserWorkspace): SkillRoutes =
        SkillRoutes(builtin, learned, overrides, chats,
            { identity, chat -> runCatching { workspace.chat(identity.userId, chat) != null }.getOrDefault(false) },
            { identity -> PersonalProfile.skillsOff(workspace.profile(identity.userId)) })
}

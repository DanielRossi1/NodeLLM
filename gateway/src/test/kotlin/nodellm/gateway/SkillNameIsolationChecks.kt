package nodellm.gateway

import nodellm.core.*
import java.nio.file.Files

/** Regression: a private skill name already used by another client was refused, which revealed that client's skill names. */
fun main() {
    val alice = Identity("alice", "a", Role.USER, Scopes.user); val bob = Identity("bob", "b", Role.USER, Scopes.user)
    fun entry(name: String, owner: String, body: String) = ModelSkills.Entry(name, "Guide $name for tests.", body, 1, owner, owner)
    val root = Files.createTempDirectory("skill-names").toFile()
    try {
        val store = ModelSkills(root)
        check(!store.save(entry("weekly-plan", "alice", "Alice's steps."), emptySet()))
        check(!store.save(entry("weekly-plan", "bob", "Bob's steps."), emptySet())) { "bob can use the same name: no cross-user existence probe" }
        check(store.visible(alice).single().body == "Alice's steps." && store.visible(bob).single().body == "Bob's steps.") { "neither sees the other's skill" }
        check(store.remove("weekly-plan", "alice") && store.visible(bob).single().body == "Bob's steps." && store.visible(alice).isEmpty()) { "removal touches only the owner's" }
        check(ModelSkills(root).visible(bob).single().owner == "bob") { "the registry stores (owner, name) pairs, so existing private skills need no migration" }
        println("Skill name isolation checks passed")
    } finally { root.deleteRecursively() }
}

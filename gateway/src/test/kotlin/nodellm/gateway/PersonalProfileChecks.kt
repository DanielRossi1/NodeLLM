package nodellm.gateway

import nodellm.core.*
import java.nio.file.Files

fun main() {
    val root=Files.createTempDirectory("personal-profile").toFile()
    try {
        val store=UserWorkspace(root)
        check(PersonalProfile.fields.keys.all { store.profile("a").get(it).asString=="" } && store.profile("a").get("theme").asString=="")
        val update=JsonInput.objectFrom("""{"occupation":"Engineer","expertise":"Beginner in Python","interests":"Robotics","responseStyle":"Brief examples","instructions":"Prefer metric units"}""".toByteArray())
        val profile=store.updateProfile("a",update)
        check(UserWorkspace(root).profile("a")==profile && store.profile("b").get("occupation").asString=="")
        val identity=Identity("a","client",Role.USER,Scopes.user)
        val request=WorkspaceRoutes(store).personalize(identity,GenerationRequest.parse("""{"prompt":"Help"}""".toByteArray()))
        check("Engineer" in request.parameters.personalInstructions && "Prefer metric units" in request.parameters.personalInstructions)
        check(identity.role==Role.USER && request.parameters.approvalMode=="ask")
        for(invalid in listOf("{\"occupation\":true}","{\"expertise\":null}","{\"role\":\"MASTER\"}","{\"interests\":\"${"x".repeat(601)}\"}","{\"theme\":\"neon\"}","{\"theme\":\"\"}","{\"theme\":\"${"x".repeat(17)}\"}")) {
            check(runCatching { store.updateProfile("a",JsonInput.objectFrom(invalid.toByteArray())) }.isFailure)
            check(store.profile("a")==profile)
        }
        val themed=store.updateProfile("a",JsonInput.objectFrom("""{"theme":"ocean"}""".toByteArray()))
        check(themed.get("theme").asString=="ocean" && UserWorkspace(root).profile("a").get("theme").asString=="ocean" && store.profile("b").get("theme").asString=="")
        check(store.updateProfile("a",JsonInput.objectFrom("""{"theme":"system"}""".toByteArray())).get("theme").asString=="system")
        val full=store.updateProfile("a",JsonInput.objectFrom("""{"instructions":"${"x".repeat(4000)}","interests":"${"y".repeat(600)}"}""".toByteArray()))
        check(PersonalProfile.instructions(full).length<=6000)
        println("Personal profile passed: persistence, owner isolation, optional legacy fields, bounded context and no permission elevation")
    } finally { root.deleteRecursively() }
}

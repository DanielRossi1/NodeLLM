package nodellm.core

/**
 * Preview with ANOTHER model resident -> release -> plan. The slider table and the plan made before the release credit what the active engine
 * frees; ModelSwap then releases it and plans again against the RAM measured after the release (free + what the release really returned).
 * Every window the preview offers must be accepted by that second plan with the same placement, for every case class of the library
 * (resident, mapped dense, looped mapped, block ring, mixture experts, vision pair), and refusals must never contradict their own numbers.
 */
fun main() {
    val mib = LibraryFixtures.MIB; val total = LibraryFixtures.TOTAL; val format = KvFormat.F16
    val pair = LibraryFixtures.qwen3vl.let { it.copy(bytes = it.bytes + ProjectorMemory.extraBytes(445_053_216L)) }
    // Active engines: resident Qwen3.5-2B with a small written KV, the same with a large written KV (long chat), and a streamed one holding no weights.
    val actives = listOf(AutomaticLimits.Loaded(false, 290 * mib, true, 1_270 * mib), AutomaticLimits.Loaded(false, 1_400 * mib, true, 1_270 * mib),
        AutomaticLimits.Loaded(false, 300 * mib, true, 0L), AutomaticLimits.Loaded(true, 300 * mib, true, 1_270 * mib),
        AutomaticLimits.Loaded(true, 300 * mib, true, 0L, streamed = true)) // last two: reloads of the resident / streamed Qwen3.5-2B
    var windows = 0; var refusals = 0
    for (loaded in actives) for (target in LibraryFixtures.all) for (before in listOf(900L, 1300L, 1800L, 2400L, 3000L, 3600L, 4500L).map { it * mib }) {
        if (loaded.sameModel && target !== LibraryFixtures.q35b2) continue   // a reload record describes the model that is loaded
        val after = before + loaded.releasedBytes
        val choice = ContextChoice.table(target, format, before, total, loaded, 1200)
        fun planAfter(ctx: Int) = runCatching { LoadPlanner.plan(target, format, after, total, null, false, ctx, false) }
        fun planBefore(ctx: Int) = runCatching { LoadPlanner.plan(target, format, before, total, loaded, false, ctx, false) }
        val tag = "${target.name} active=${loaded.weightsBytes shr 20}/${loaded.kvBytes shr 20} free=${before shr 20}"
        if (!choice.canLoad) { check(planAfter(choice.minimum).isFailure) { "$tag: nothing offered but the release makes ${choice.minimum} load" }; continue }
        for (row in choice.rows.filter { it.placement != ContextChoice.Placement.IMPOSSIBLE }) {
            val now = planAfter(row.context).getOrElse { throw AssertionError("$tag: offered ${row.context} refused after release: ${it.message}") }
            val earlier = planBefore(row.context).getOrElse { throw AssertionError("$tag: offered ${row.context} refused before release: ${it.message}") }
            check(now.streamed == earlier.streamed && now.context == row.context) { "$tag: ${row.context} placement differs before/after release" }
            check((row.placement == ContextChoice.Placement.RAM) == !now.streamed) { "$tag: ${row.context} previewed ${row.placement}, planned streamed=${now.streamed}" }
            windows++
        }
        val next = ContextChoice.steps(choice.minimum, ContextChoice.maximum(target)).firstOrNull { it > choice.maximum }
        if (next != null) check(planAfter(next).isFailure) { "$tag: slider stops at ${choice.maximum} but $next loads after release" }
        val auto = runCatching { LoadPlanner.plan(target, format, before, total, loaded, true, 2048, false) }.getOrNull()
        if (auto != null) check(runCatching { LoadPlanner.plan(target, format, after, total, null, true, 2048, false) }.getOrNull()?.context == auto.context) { "$tag: automatic plan differs after release: $auto vs ${runCatching { LoadPlanner.plan(target, format, after, total, null, true, 2048, false) }}" }
        // Refusals state numbers that agree with each other: the need exceeds the free RAM it is compared with.
        if (next != null) planAfter(next).exceptionOrNull()?.message?.let { message ->
            val figures = Regex("(\\d+) MiB free(?: plus about (\\d+) MiB released)?, and a context of (\\d+) tokens needs about (\\d+) MiB free").find(message)
            if (figures != null) check(figures.groupValues[4].toLong() > figures.groupValues[1].toLong()) { "$tag: contradictory refusal: $message" }
            check(message.contains("even with streamed weights") && message.contains("$next tokens")) { "$tag: refusal does not name the window: $message" }
            refusals++
        }
    }
    // Vision pair: planned resident with the projector reserved, before the release (credited) and after it.
    for (loaded in actives) for (before in listOf(1300L, 1800L, 2400L, 3000L, 3600L).map { it * mib }) {
        val early = LoadPlanner.residentPlan(pair, format, before, total, loaded, true, 2048)
        val late = LoadPlanner.residentPlan(pair, format, before + loaded.releasedBytes, total, null, true, 2048)
        check(early?.context == late?.context) { "vision pair free=${before shr 20}: before ${early?.context} after ${late?.context}" }
        windows++
    }
    // A manual window the free RAM cannot take: the message names that window and a need above the free RAM (the release smoke printed 3277 free against 773 needed).
    val refused = runCatching { LoadPlanner.plan(LibraryFixtures.nanbeige, format, 2000 * mib, total, null, false, 15360, false) }.exceptionOrNull()?.message!!
    check("a context of 15360 tokens needs about" in refused && !refused.contains("smallest context")) { refused }
    // A streamed same-model reload holds no weights in RAM: they are charged again, unlike a resident record reporting none.
    check(AutomaticLimits.Loaded(true, 0L, true, 0L, streamed = true).chargedWeights(LibraryFixtures.q35b2) == LibraryFixtures.q35b2.bytes) { "streamed reload charges weights" }
    check(AutomaticLimits.Loaded(true, 0L, true, 0L).chargedWeights(LibraryFixtures.q35b2) == 0L) { "resident reload with no held weights charges none" }
    println("Release swap checks passed ($windows offered windows and vision plans accepted after release, $refusals refusals consistent)")
}

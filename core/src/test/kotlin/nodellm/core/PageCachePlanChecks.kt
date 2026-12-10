package nodellm.core

import java.io.File

/**
 * Kotlin mirror of native dense_page_cache_plan against native/placement-vectors.txt, the table native/placement-tests.cpp reads too:
 * every case, the shared constants (page-cache credit, ring margins) and the credit boundary must agree on both sides.
 */
fun main() {
    val lines = File("native/placement-vectors.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    var cases = 0
    for (line in lines) {
        val f = line.split(" ")
        when (f[0]) {
            "const" -> {
                val expected = mapOf("credit" to PageCachePlan.CREDIT_BYTES, "ring_margin" to StreamLayout.RING_MARGIN_BYTES, "mixture_margin" to StreamLayout.HEADROOM_BYTES)
                check(expected[f[1]] == f[2].toLong()) { "constant ${f[1]}: Kotlin ${expected[f[1]]}, table ${f[2]}" }
            }
            "margin" -> {
                val layout = StreamLayout(1, 1, 1, f[1] == "mixture")
                check(StreamLayout.charge(layout)!! - layout.requiredWeightsBytes == f[2].toLong()) { "ring margin for ${f[1]}" }
            }
            "case" -> {
                val plan = PageCachePlan.decide(f[2].toLong(), f[1] == "mixture", f[3].toLong(), f[4].toInt(), f[5] == "1")
                check(plan.pageCache == (f[6] == "1") && plan.populate == (f[7] == "1")) { "vector differs from the native plan: $line -> $plan" }
                cases++
            }
        }
    }
    check(cases >= 100) { "only $cases vectors" }
    // Room: MemAvailable minus the reserve, never negative, unknown RAM gives none.
    check(PageCachePlan.room(3600L shl 20, 971L shl 20) == (2629L shl 20) && PageCachePlan.room(null, 1) == 0L && PageCachePlan.room(100, 100) == 0L)
    // A layout without a tensor table (older record) has no page-cache decision.
    check(PageCachePlan.forLayout(StreamLayout(1, 1, 1, false), 1L shl 40, false) == null)
    println("Page-cache plan checks passed: $cases native vectors, constants and the credit boundary agree")
}

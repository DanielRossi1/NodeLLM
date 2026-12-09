package nodellm.gateway

import nodellm.core.KvCacheMode

/** The KV precision warning appears only for a tool-enabled turn with a cache below F16. */
fun main() {
    check(KvPrecisionNote.forRun(KvCacheMode.F16, true) == null) { "F16 warned" }
    check(KvPrecisionNote.forRun(KvCacheMode.Q8_0, false) == null) { "turn without tools warned" }
    check(KvPrecisionNote.forRun(null, true) == null) { "unknown cache warned" }
    val note = KvPrecisionNote.forRun(KvCacheMode.Q4_0, true)
    check(note != null && "Q4_0" in note && "below F16" in note) { "missing note: $note" }
    println("KvPrecisionNoteChecks passed")
}

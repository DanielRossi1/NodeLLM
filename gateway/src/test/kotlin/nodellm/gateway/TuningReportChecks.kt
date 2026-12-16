package nodellm.gateway

import nodellm.core.*

fun main() {
    val tuned = TuningOutcome(TuningState.TUNED, 3, 4, emptyList(), TuningCache.COMPLETE, benches = 16, runMillis = 320_000L)
    check(TuningReport.resultLine(tuned) == "Thread sweep result: state=TUNED decode=3 batch=4 benches=16 runMs=320000 stop=complete") {
        "tuned line: ${TuningReport.resultLine(tuned)}"
    }
    val kept = TuningOutcome(TuningState.KEPT, 3, 2, emptyList(), "thermal:end", benches = 9, runMillis = 150_000L)
    check(TuningReport.resultLine(kept) == "Thread sweep result: state=KEPT decode=kept 3 batch=kept 2 benches=9 runMs=150000 stop=thermal:end") {
        "kept line: ${TuningReport.resultLine(kept)}"
    }
    val unmeasured = TuningOutcome(TuningState.KEPT, 4, 4, emptyList(), TuningGate.MODEL_CHANGED)
    check(TuningReport.resultLine(unmeasured) == "Thread sweep result: state=KEPT decode=kept 4 batch=kept 4 benches=0 runMs=0 stop=model-changed") {
        "a sweep that never benched: ${TuningReport.resultLine(unmeasured)}"
    }
    check(TuningReport.resultLine(kept).startsWith("Thread sweep result: ") && !TuningReport.resultLine(kept).contains("\n")) { "one line per sweep" }
    println("TuningReport checks passed: one result line per sweep with the chosen counts or kept counts, benches and run time")
}

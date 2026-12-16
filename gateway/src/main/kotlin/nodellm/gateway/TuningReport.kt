package nodellm.gateway

/** Text of a finished sweep for the device log: one line per sweep, so a result is never invisible again. */
object TuningReport {
    /**
     * "Thread sweep result: state=TUNED decode=4 batch=4 benches=16 runMs=320000 stop=complete". A tuned phase shows its chosen
     * count; a kept sweep shows the counts in use as "kept N", since nothing was stored.
     */
    fun resultLine(outcome: TuningOutcome): String {
        val tuned = outcome.state == TuningState.TUNED
        val decode = if (tuned) "${outcome.decode}" else "kept ${outcome.decode}"
        val batch = if (tuned) "${outcome.batch}" else "kept ${outcome.batch}"
        return "Thread sweep result: state=${outcome.state} decode=$decode batch=$batch benches=${outcome.benches} " +
            "runMs=${outcome.runMillis} stop=${outcome.stopReason}"
    }
}

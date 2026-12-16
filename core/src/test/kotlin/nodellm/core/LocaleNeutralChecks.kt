package nodellm.core

import java.time.ZoneId
import java.time.ZonedDateTime

/** Regression (determinism audit F09): machine text that reaches the prompt or API results uses ASCII digits and '.' under every default locale. Run with -Duser.language=ar -Duser.country=SA and -Duser.language=tr -Duser.country=TR. */
fun main() {
    val now = ZonedDateTime.of(2026, 12, 13, 9, 5, 0, 0, ZoneId.of("Europe/Rome"))
    val note = NowContext.turnNote(now)
    check(note == "The node's local time is 09:05 (Europe/Rome, UTC+01:00; UTC 08:05). ${TurnTail.LANGUAGE}") { "turn note under ${java.util.Locale.getDefault()}: $note" }
    val raw = NativeSelfTest.parse("""{"cpu":{"prefillTps":90.0,"decodeTps":11.0,"error":null},"gpu":{"prefillTps":40.0,"decodeTps":8.5,"error":null},
        "firstTopMatch":true,"maxLogitDiff":3.5,"agreeingTokens":32,"decodeTokens":32,"promptTokens":200}""")
    val reason = GpuSelfTestVerdict.judge(raw, "key", 1L).reason
    check(reason == "first-step logits differ by 3.50 (limit 2.0)") { "self-test reason under ${java.util.Locale.getDefault()}: $reason" }
    println("Locale-neutral checks passed under ${java.util.Locale.getDefault()}: ASCII digits and decimal point")
}

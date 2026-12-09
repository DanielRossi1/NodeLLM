package nodellm.android

import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * Node clock for tests that compare generated text across requests. Without it the prompt of a STANDARD turn ends with
 * the wall-clock minute (NowContext.turnNote), so two runs a minute apart are different prompts and greedy output
 * may legitimately differ. Pin the clock in every test that asserts identical output.
 */
object FixedClock {
    val NOW: ZonedDateTime = ZonedDateTime.of(2026, 12, 7, 12, 0, 0, 0, ZoneOffset.UTC)
}

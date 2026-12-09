package nodellm.core

/** Automatic context/output from free RAM; numbers mirror MiniCPM5 Q4_K_M measured on the target phone. */
fun main() {
    val mib = 1L shl 20
    val model = ModelDescriptor("llama", "MiniCPM5", "Q4_K_M", listOf("text"), 131072, 1_561_318_368,
        layers = 42, keyDimensions = 128, valueDimensions = 128, kvHeads = 2)
    check(model.kvBytes(8192) == 352_321_536L) { "per-token KV must match the engine allocation at 8192" }
    fun limits(available: Long, loaded: AutomaticLimits.Loaded? = null, descriptor: ModelDescriptor = model, cache: KvCacheMode = KvCacheMode.F16) =
        AutomaticLimits.compute(descriptor, cache, available, loaded)

    // Regression: the fixed 2048/512 fallback truncated every long answer although RAM allowed far more.
    // Policy: automatic context never exceeds the engine ceiling (32768), even with abundant RAM; output is half the context.
    val cold = limits(4096 * mib)
    check(cold.contextSize == RuntimeLimits.AUTOMATIC_CONTEXT_CAP && cold.maximumTokens == RuntimeLimits.AUTOMATIC_CONTEXT_CAP / 2 && !cold.ramLimited) { cold.toString() }
    check(RuntimeLimits.AUTOMATIC_CONTEXT_CAP == 32768 && RuntimeLimits.MAX_CONTEXT > RuntimeLimits.AUTOMATIC_CONTEXT_CAP) { "cap" }
    // Small-KV model (about 384 MiB of cache at 32768): the full trained length is chosen when RAM covers it.
    val smallKv = model.copy(layers = 24, keyDimensions = 64, valueDimensions = 64, kvHeads = 2, contextLength = 32768, bytes = 900_000_000L)
    check(smallKv.kvBytes(16384) == 24L * 2 * 128 * 2 * 16384) { "small KV formula" }
    val roomy = AutomaticLimits.compute(smallKv, KvCacheMode.F16, 4096 * mib, null)
    check(roomy.contextSize == 32768 && roomy.fits == true && !roomy.ramLimited) { "full trained length: $roomy" }
    check(limits(64 * 1024 * mib).contextSize == RuntimeLimits.AUTOMATIC_CONTEXT_CAP) { "cap ignored" }

    // Reload of the loaded model: its weights stay counted in used RAM, its resident KV is released.
    val measured = AutomaticLimits.Loaded(sameModel = true, kvBytes = 352_321_536, cacheResident = true)
    val reload = limits(1_962_291_200, measured)
    check(reload.contextSize == RuntimeLimits.AUTOMATIC_CONTEXT_CAP && reload.freeBytes == 1_962_291_200L + 352_321_536L) { reload.toString() }

    // Tight RAM: the minimum needs only the margin and KV.
    // 800 MiB free: 288 MiB of KV after the margin holds 7022 tokens, so the largest multiple of 1024 is 6144.
    val tight = limits(800 * mib, AutomaticLimits.Loaded(true, 0, false))
    check(tight.contextSize == 6144 && tight.maximumTokens == 3072 && tight.ramLimited && tight.fits == true) { "$tight" }
    check(model.kvBytes(4096)!! + 512 * mib <= 800 * mib && model.kvBytes(8192)!! + 512 * mib > 800 * mib)
    // Regression (23 Nov, phone 2141,7 MiB available, 5,2 GB total): MiniCPM5 weights + 8192 KV + margin fit the resident budget,
    // so the automatic context must be 8192; no extra 1 GiB of headroom is required for growth.
    val phoneTotal = 5_583_457_484L
    val phoneRoom = AutomaticLimits.compute(model, KvCacheMode.F16, (2141.7 * mib).toLong(), null, totalBytes = phoneTotal)
    // The budget leaves about 660 MiB for KV: the largest multiple of 1024 that fits is 15360 (16384 needs 672 MiB), above the old 8192.
    check(phoneRoom.contextSize == 15360 && phoneRoom.fits == true && phoneRoom.ramLimited) { "$phoneRoom" }
    check(phoneRoom.contextSize % AutomaticLimits.CONTEXT_STEP == 0 && model.kvBytes(16384)!! + 2001L * mib > ResidentBudget.bytes((2141.7 * mib).toLong(), phoneTotal) + 1 * mib) { "a larger step must not fit" }
    // Candidates step down: exactly the 4096 budget (KV + margin, weights already resident) selects 4096, not 2048.
    val exact4096 = model.kvBytes(4096)!! + RuntimeLimits.RUNTIME_MARGIN_BYTES
    val step = AutomaticLimits.compute(model, KvCacheMode.F16, exact4096, AutomaticLimits.Loaded(true, 0, false), totalBytes = null)
    check(step.contextSize == 4096 && step.ramLimited) { "$step" }
    check(limits(2048 * mib, AutomaticLimits.Loaded(true, 0, false)).contextSize >= RuntimeLimits.LEGACY_CONTEXT) { "8192 fits" }

    // Stable across reloads: a larger resident cache lowers free RAM by the same amount it credits.
    val small = limits(1500 * mib, AutomaticLimits.Loaded(true, model.kvBytes(4096)!!, true))
    val large = limits(1500 * mib - (model.kvBytes(8192)!! - model.kvBytes(4096)!!), AutomaticLimits.Loaded(true, model.kvBytes(8192)!!, true))
    check(small.contextSize == large.contextSize) { "$small / $large" }
    // An F16 cache never used is not resident yet: no credit, so no double counting.
    check(limits(1500 * mib, AutomaticLimits.Loaded(true, model.kvBytes(8192)!!, false)).contextSize < small.contextSize + 8192)

    // A different model must also fit its weights; with too little RAM the old minimum is still attempted.
    val other = limits(1024 * mib, AutomaticLimits.Loaded(false, 0, false))
    check(other.contextSize == AutomaticLimits.MINIMUM_CONTEXT && other.ramLimited) { other.toString() }
    // Regression: a minimum that does not fit is reported as such, not as a usable 2048 context.
    check(other.fits == false && cold.fits == true && limits(3000 * mib).fits == true) { "fit verdict: $other" }
    check(limits(1024 * mib, AutomaticLimits.Loaded(false, 0, false), cache = KvCacheMode.F16).fits == false)
    // Regression (22 Nov, Galaxy A52s): MiniCPM5 Q4_0 KV with 1916092 kB MemAvailable. The minimum does not fit by estimate
    // (weights + 512 MiB margin alone exceed it), so the verdict is false, but the context is still the 2048 minimum for the runtime to try.
    val phoneAvailable = 1_916_092L * 1024
    val phone = limits(phoneAvailable, cache = KvCacheMode.Q4_0)
    check(phone.contextSize == AutomaticLimits.MINIMUM_CONTEXT && phone.fits == false && phone.ramLimited) { "phone: $phone" }
    check(phone.kvBytes == 24_772_608L && model.kvBytes(2048, KvCacheMode.Q4_0) == phone.kvBytes) { "phone KV: ${phone.kvBytes}" }

    // Quantized KV holds more context in the same RAM; model and engine ceilings always apply.
    val tightRam = AutomaticLimits.Loaded(true, 0, false)
    check(limits(800 * mib, tightRam, cache = KvCacheMode.Q8_0).contextSize > limits(800 * mib, tightRam).contextSize) { "quantized KV" }
    check(limits(8192 * mib, descriptor = model.copy(contextLength = 4096)).contextSize == 4096)
    check(limits(8192 * mib, descriptor = model.copy(contextLength = 5000)).contextSize == 5000) { "ceilings that are not 1024 multiples" }
    val unknown = limits(8192 * mib, descriptor = model.copy(layers = null))
    check(unknown.contextSize == RuntimeLimits.LEGACY_CONTEXT && unknown.kvBytes == null) { "unknown KV layout keeps the fixed ceiling" }
    // Reasoning budget: always leaves room for an answer; caps per effort bound the time spent thinking.
    check(ReasoningBudget.tokens("high", 16384) == 1536 && ReasoningBudget.tokens("medium", 16384) == 1024 && ReasoningBudget.tokens("low", 16384) == 512) { "rumination regression: high stops after ~3 minutes" }
    check(ReasoningBudget.tokens("high", 512) == 256 && ReasoningBudget.tokens("auto", 2048) == 1024 && ReasoningBudget.tokens("high", 1) == 1)
    check(runCatching { ReasoningBudget.tokens("extreme", 512) }.isFailure && runCatching { ReasoningBudget.tokens("high", 0) }.isFailure)
    println("Automatic limits checks passed: RAM-derived context, half output, reload credit, stability, minimum, KV formats, ceilings and reasoning budgets")
}

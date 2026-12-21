package nodellm.core

/** Saving the preset of the loaded model uses the load's answer-limit rule (ContextChoice.outputFor), not a bare context / 2. */
fun main() {
    val automatic = ModelPreset(contextSize = 2048, automatic = true, generation = SamplingSettings(maximumTokens = 77))
    val manual = automatic.copy(automatic = false)
    // Fixed prompt that binds: half of the window would leave no room for the instructions and one short message.
    val context = 2048; val fixed = 1800
    val planned = ContextChoice.outputFor(context, fixed)
    check(planned < context / 2) { "the fixed prompt must bind in this scenario: $planned" }
    check(ContextChoice.loadedGeneration(automatic, context, fixed).maximumTokens == planned) { "automatic save follows the planner" }
    check(ContextChoice.loadedGeneration(automatic, 8192, 1200).maximumTokens == 4096) { "unconstrained: half of the window" }
    check(ContextChoice.loadedGeneration(manual, context, fixed).maximumTokens == 77) { "manual keeps its own number" }
    check(ContextChoice.loadedGeneration(automatic, null, fixed).maximumTokens == 77) { "no resident window: unchanged" }
    check(ContextChoice.loadedGeneration(automatic, 128, 4000).maximumTokens == 1) { "never below one token" }
    println("Loaded generation checks passed: save while loaded uses outputFor")
}

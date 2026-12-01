package nodellm.core

fun main() {
    val mib = { value: Double -> (value * 1024 * 1024).toLong() }
    val log = listOf(
        "load_tensors:   CPU_REPACK model buffer size =   450.00 MiB",
        "load_tensors:   CPU_Mapped model buffer size =    12.50 MiB",
        "load_tensors: loaded CPU backend from libggml-cpu-android_armv8.2_2.so",
        "llama_model_loader: mmap is not available, so tensor blk.0 is loaded into RAM in full")
    check(LoadLogParser.bufferMiB(log) == mapOf("CPU_REPACK" to 450.0, "CPU_Mapped" to 12.5)) { "buffer lines parsed" }
    check(LoadLogParser.bufferMiB(listOf("load_tensors: CPU model buffer size = abc MiB", "garbage")).isEmpty()) { "malformed lines ignored" }
    check(LoadLogParser.mmapFallbacks(log) == 1 && LoadLogParser.mmapFallbacks(emptyList()) == 0) { "mmap fallback counted" }

    // Breakdown rows from native: name, model, context, compute. Malformed rows are dropped, never guessed.
    val rows = listOf("CPU_REPACK\t471859200\t0\t1024", "CPU\t1000\t2000\t3000", "CPU\tbad\t1\t1", "CPU\t1")
    check(RuntimeLoadSummary.parseBreakdown(rows) == listOf(BufferBytes("CPU_REPACK", 471859200L, 0, 1024), BufferBytes("CPU", 1000, 2000, 3000))) { "breakdown rows" }

    // Resident load with repack: weights are anonymous RAM and counted as such.
    val resident = RuntimeLoadSummary.build("android_armv8.2_2", LoadedRuntime(false, true, 256, 256, 4096),
        listOf(BufferBytes("CPU_REPACK", mib(450.0), 1000, 2000)), log)
    check(resident["anonymousWeightBytes"] == mib(450.0) && resident["fileMappedWeightBytes"] == 0L) { "resident repack is anonymous" }
    check(resident["loadMode"] == "AUTO" && resident["breakdownSource"] == "llama-api" && resident["cpuVariant"] == "android_armv8.2_2")
    check(resident["kvBytes"] == 1000L && resident["computeBytes"] == 2000L && resident["mmapFallbackWarnings"] == 1)

    // Streaming without repack: the mmap-ed default CPU buffer holds the weights, nothing is anonymous.
    val streamed = RuntimeLoadSummary.build(null, LoadedRuntime(true, false, 512, 512, 2048),
        listOf(BufferBytes("CPU", mib(600.0), 0, 0)), emptyList())
    check(streamed["anonymousWeightBytes"] == 0L && streamed["fileMappedWeightBytes"] == mib(600.0)) { "streaming weights are file-mapped" }
    check(streamed["loadMode"] == "MMAP" && streamed["repack"] == false && streamed["batch"] == 512 && streamed["microBatch"] == 512)

    // No breakdown yet (lazy F16 context): the log buffer lines are the source, with the same residency rules.
    val fallback = RuntimeLoadSummary.build("android_armv8.2_2", LoadedRuntime(false, true, 256, 256, 4096), emptyList(), log)
    check(fallback["breakdownSource"] == "log-lines" && fallback["anonymousWeightBytes"] == mib(450.0) && fallback["fileMappedWeightBytes"] == 0L)
    check(fallback["logBufferMiB"] == mapOf("CPU_REPACK" to 450.0, "CPU_Mapped" to 12.5) && fallback["logLines"] == 4)
    // Weights in RAM (use_mmap off): the default CPU buffer is anonymous too, so no weight bytes are file-mapped.
    val ram = RuntimeLoadSummary.build("android_armv8.2_2", LoadedRuntime(false, true, 256, 256, 4096, weightsInRam = true),
        listOf(BufferBytes("CPU_REPACK", mib(150.0), 0, 0), BufferBytes("CPU", mib(300.0), 0, 0)), emptyList())
    check(ram["anonymousWeightBytes"] == mib(450.0) && ram["fileMappedWeightBytes"] == 0L && ram["loadMode"] == "NONE" && ram["weightsInRam"] == true)
    check(RuntimeLoadSummary.residency("CPU", streaming = false) == "default-cpu" && RuntimeLoadSummary.residency("CPU", false, true) == "anonymous")
    println("Runtime load summary passed: buffer log parsing, native breakdown rows, residency for resident/streaming and log fallback")
}

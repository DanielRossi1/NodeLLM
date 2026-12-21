package nodellm.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.util.Log
import nodellm.gateway.SupertonicFiles
import nodellm.gateway.TtsBench
import nodellm.gateway.TtsBenchConfig
import nodellm.gateway.TtsBenchResult
import nodellm.gateway.TtsCpuSets
import java.io.File

/**
 * Debug builds only (src/debug): `adb shell am broadcast -n nodellm.android/.TtsBenchReceiver --es steps 2,3,5 --es threads 2,4 --es pins free,perf
 * --es texts short,mid,long --ei reps 3 --es tag run1`. Sweeps the active voice model over the cross product on this phone with engines of its own
 * (the node's resident engine and chat model are untouched) and writes files/tts-bench/<tag>/summary.tsv plus one WAV per config.
 * Refuses to start when a model job is running or free RAM is below [MIN_FREE_KB]. Progress is logged under the tag NodeLLM.TtsBench.
 */
class TtsBenchReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0) return
        val app = context.applicationContext
        val tag = intent.getStringExtra("tag")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,40}")) } ?: "run"
        if (!running.compareAndSet(false, true)) { Log.w(LOG, "a benchmark is already running"); return }
        Thread({ try { run(app, intent, tag) } catch (error: Throwable) { Log.e(LOG, "benchmark failed: $error") } finally { running.set(false) } }, "nodellm-tts-bench").start()
    }

    private fun run(context: Context, intent: Intent, tag: String) {
        val node = (context as NodeApplication).node
        AndroidTtsLibrary.error()?.let { Log.e(LOG, "voice library unavailable: $it"); return }
        val voice = node.voiceModels.active.current() ?: run { Log.e(LOG, "no active voice model"); return }
        if (!node.engine.idle()) { Log.e(LOG, "a model job is running; not measuring"); return }
        val free = freeKb()
        if (free < MIN_FREE_KB) { Log.e(LOG, "free RAM $free kB below $MIN_FREE_KB kB; not measuring"); return }
        val steps = intent.getStringExtra("steps").ints("2,3,4,5,8")
        val threads = intent.getStringExtra("threads").ints("2,3,4")
        val pins = (intent.getStringExtra("pins") ?: "free,perf").split(',').map { it.trim() }
        val chosen = (intent.getStringExtra("texts") ?: "mid").split(',').map { it.trim() }
        val reps = intent.getIntExtra("reps", 3)
        val topology = node.cpuTopology
        val sets = TtsCpuSets.options(topology).toMap()
        val configs = pins.filter { it in sets }.flatMap { pin -> threads.flatMap { t -> steps.map { s -> TtsBenchConfig(s, t, sets.getValue(pin), pin) } } }
        val texts = TEXTS.filterKeys { it in chosen }
        val folder = File(context.filesDir, "tts-bench/$tag").apply { mkdirs() }
        val summary = File(folder, "summary.tsv")
        summary.writeText(TtsBenchResult.HEADER + "\n")
        Log.i(LOG, "topology ${topology.clusters.map { "${it.maxFrequencyKHz}kHz:${it.cores}" }} masks ${sets.mapValues { "0x" + java.lang.Long.toHexString(it.value) }} configs ${configs.size} texts ${texts.keys} reps $reps free ${free / 1024} MB")
        val files = SupertonicFiles(voice.path("duration_predictor"), voice.path("text_encoder"), voice.path("vector_estimator"), voice.path("vocoder"),
            voice.path("config"), voice.path("unicode_indexer"), voice.path("voice_style"))
        val bench = TtsBench(files, voice.voice, "it", { processRssKb() }, { config, wav -> File(folder, "phone-${config.label}.wav").writeBytes(wav) },
            wavText = chosen.firstOrNull { it in TEXTS }, log = { row -> Log.i(LOG, row); summary.appendText(row + "\n") })
        bench.run(configs, texts, reps)
        Log.i(LOG, "benchmark finished: ${summary.path}")
    }

    private fun String?.ints(fallback: String) = (this ?: fallback).split(',').mapNotNull { it.trim().toIntOrNull() }

    private fun processRssKb(): Long = runCatching { File("/proc/self/status").useLines { TtsBench.parseVmRssKb(it) } }.getOrDefault(0L)

    private fun freeKb(): Long =File("/proc/meminfo").useLines { lines -> lines.firstOrNull { it.startsWith("MemAvailable:") }?.filter { it.isDigit() }?.toLong() } ?: 0L

    companion object {
        private const val LOG = "NodeLLM.TtsBench"
        private const val MIN_FREE_KB = 1_000_000L
        private val running = java.util.concurrent.atomic.AtomicBoolean(false)
        val TEXTS = linkedMapOf(
            "short" to "Ciao!",
            "first" to "Domani mattina ho un appuntamento dal dottore.",
            "mid" to "Domani mattina alle nove ho un appuntamento dal dottore, poi vado a fare la spesa al mercato del paese.",
            "long" to "Buongiorno! Oggi il tempo è sereno, con qualche nuvola nel pomeriggio. Ti consiglio di portare un ombrello leggero, perché in serata potrebbe piovere. " +
                "Se vuoi, posso anche ricordarti gli impegni della settimana e preparare un elenco delle cose da comprare per la cena di sabato.")
    }
}

package nodellm.android

import android.annotation.TargetApi
import android.content.Context
import android.os.Build
import android.os.PerformanceHintManager
import android.os.Process
import android.util.Log
import nodellm.core.AdpfPacing
import nodellm.core.ThermalBand

/**
 * ADPF hint session (PerformanceHintManager, API 31+) for one generation: the decode thread and the native compute workers
 * report the duration of every token or prefill chunk, so the system scheduler and governor see the real cadence.
 * [AdpfPacing] decides what to report; unsupported devices and refused sessions make every call a no-op.
 * Reporting is cheap (no allocation), but a session exists for one request only, so a changed thread set never lingers.
 */
@TargetApi(31) // every platform call is behind `manager`, which exists only on API 31+
class AdpfHints(context: Context, private val workerTids: () -> IntArray, private val band: () -> ThermalBand) {
    private val manager: PerformanceHintManager? =
        if (Build.VERSION.SDK_INT >= 31) context.getSystemService(PerformanceHintManager::class.java) else null
    private val pacing = AdpfPacing()
    @Volatile private var session: PerformanceHintManager.Session? = null

    /** Opens the session on the calling (decode) thread; [streaming] selects power-efficient scheduling together with the thermal band. */
    fun begin(streaming: Boolean) {
        end()
        val hints = manager ?: return
        pacing.reset()
        val tids = (intArrayOf(Process.myTid()) + runCatching { workerTids() }.getOrDefault(IntArray(0))).filter { it > 0 }.distinct().toIntArray()
        session = runCatching { hints.createHintSession(tids, INITIAL_TARGET_NANOS) }.onFailure { Log.w("NodeLLM", "ADPF session refused: ${it.message}") }.getOrNull()
        if (Build.VERSION.SDK_INT >= 35) session?.let { runCatching { it.setPreferPowerEfficiency(AdpfPacing.preferPowerEfficiency(streaming, band())) } }
    }

    /** Call at every token or prefill chunk boundary on the decode thread. */
    fun onWork() {
        val open = session ?: return
        val report = pacing.onWork(System.nanoTime()) ?: return
        runCatching { report.newTargetNanos?.let(open::updateTargetWorkDuration); open.reportActualWorkDuration(report.actualNanos) }
    }

    fun end() { session?.let { runCatching { it.close() } }; session = null }

    private companion object { const val INITIAL_TARGET_NANOS = 80_000_000L }
}

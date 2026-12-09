package nodellm.android

import nodellm.core.GpuSelfTestResult

/** The "inferenceDevice" field of the master snapshot: choice, active device, GPU findings and the measured self-test speeds. */
object GpuDeviceView {
    fun snapshot(node: NodeRuntime, running: Boolean): Map<String, Any?> {
        val gpu = node.gpu
        val record = node.modelStorage.activeRecord()
        val preset = record?.let { node.modelStorage.preset(it.id) }
        val probe = gpu.probe()
        val result = gpu.result(record?.sha256)
        val blocked = when {
            record == null || preset == null -> if (probe.available) "Load a model first: the GPU check runs on it." else probe.reason
            else -> nodellm.core.DeviceChoice.blocked(probe, result, gpu.limit(preset, preset.kvFormat, preset.streaming))
        }
        return linkedMapOf("selected" to gpu.selected().name, "active" to gpu.active.name, "fallbackReason" to gpu.fallbackReason,
            "gpuAvailable" to probe.available, "gpuDevice" to probe.device.ifEmpty { null }, "gpuDriver" to probe.driver.ifEmpty { null }, "gpuMemoryBytes" to probe.memoryBytes,
            "gpuReason" to probe.reason, "canSelectGpu" to (blocked == null), "gpuBlockedReason" to blocked, "selfTestRunning" to running, "selfTest" to result?.let(::view))
    }

    private fun view(result: GpuSelfTestResult) = linkedMapOf("passed" to result.passed, "reason" to result.reason, "cpuPrefillTps" to result.cpuPrefillTps,
        "cpuDecodeTps" to result.cpuDecodeTps, "gpuPrefillTps" to result.gpuPrefillTps, "gpuDecodeTps" to result.gpuDecodeTps, "agreeingTokens" to result.agreeingTokens,
        "decodeTokens" to result.decodeTokens, "maxLogitDiff" to result.maxLogitDiff, "finishedAt" to result.finishedAt)
}

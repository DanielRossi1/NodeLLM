package nodellm.android

import nodellm.core.KvFormat

/** Arguments of [NativeBackend.nativeLoad], read by field name in native/load-request-jni.cpp: keep the names in step. */
internal class NativeLoadRequest(
    @JvmField val path: ByteArray,
    @JvmField val contextSize: Int,
    @JvmField val threads: Int,
    @JvmField val threadsBatch: Int,
    kv: KvFormat,
    @JvmField val batch: Int,
    @JvmField val microBatch: Int,
    @JvmField val streaming: Boolean,
    @JvmField val streamingReserve: Long,
    @JvmField val weightsInRam: Boolean,
    @JvmField val gpu: Boolean,
    /** Opt-in: fused attention once the unfused scores would exceed 128 MiB (native/flash-attention-policy.hpp). */
    @JvmField val flashMemoryGuard: Boolean = false,
    /** MTP draft head when the GGUF has one; false turns it off (master setting). */
    @JvmField val mtpDrafts: Boolean = false,
    /** MTP draft rows: -1 default (16384), 0 full head, K the first K rows (native/mtp-draft-rows.hpp). */
    @JvmField val mtpDraftRows: Int = -1,
    /** Diagnostics only (see [PlacementOverride]): 0 automatic. */
    @JvmField val placement: Int = PlacementOverride.mode,
) {
    @JvmField val cacheK: Int = kv.key.ggmlType
    @JvmField val cacheV: Int = kv.value.ggmlType
}

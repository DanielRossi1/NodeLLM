package nodellm.core

import java.lang.reflect.Modifier
import java.security.MessageDigest

/**
 * Pins the persisted shape of library records. Gson stores every non-transient field of [LocalModel], [ModelDescriptor],
 * [StreamLayout] and [KvClass]; a field added without a [ModelRegistry.DESCRIPTOR_VERSION] bump leaves saved records
 * without it forever (the phone's OLMoE record lacked streamLayout at version 2). Changing this hash therefore requires
 * bumping the version and recording the new hash here.
 */
fun main() {
    val shape = listOf(LocalModel::class.java, ModelDescriptor::class.java, StreamLayout::class.java, KvClass::class.java)
        .joinToString(";") { type ->
            type.simpleName + ":" + type.declaredFields
                .filter { !Modifier.isStatic(it.modifiers) && !Modifier.isTransient(it.modifiers) }
                .map { it.name }.sorted().joinToString(",")
        }
    val digest = MessageDigest.getInstance("SHA-256").digest(shape.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
    val pinned = mapOf(3 to PINNED_SHAPE_V3, 4 to PINNED_SHAPE_V3, 5 to PINNED_SHAPE_V3, 6 to PINNED_SHAPE_V3, 7 to PINNED_SHAPE_V3, 8 to PINNED_SHAPE_V8, 9 to PINNED_SHAPE_V9, 10 to PINNED_SHAPE_V10, 11 to PINNED_SHAPE_V10, 12 to PINNED_SHAPE_V12) // v12: speech (ggml) descriptor field; v11: quantisation labels only, no field change; v10: imageFamily diffusion kind; v9: compute-buffer inputs and page-cache plan fields; v8: projector association fields; v4: minicpm5_moe KV layout is now read; v5: nanbeige KV layout (num_loops); v7: looped graphs charge the whole mapped file
    check(pinned[ModelRegistry.DESCRIPTOR_VERSION] == digest) {
        "Persisted descriptor fields changed (shape $shape, sha256 $digest). Bump ModelRegistry.DESCRIPTOR_VERSION and pin the new hash here."
    }
    println("Registry shape checks passed: persisted descriptor fields match DESCRIPTOR_VERSION ${ModelRegistry.DESCRIPTOR_VERSION}")
}

private const val PINNED_SHAPE_V3 = "7eab503f4ca62b868871d12a0232f395bed69fdcc07de93dbac933f4e667f2ae"

private const val PINNED_SHAPE_V8 = "104d9bc0cb79ddd9ccc23be168f0d997615ac87d4f0dd131a0b62d4fc70c9589"

private const val PINNED_SHAPE_V9 = "d22ff856ab023b8e4e82629b258a7e06cf69e49d8d82253c9dfde12bc8c78b08"

private const val PINNED_SHAPE_V10 = "c96a4ad5a74d72eb603ba54dcc839941eb4695e0b29bbfe808631af533487337"

private const val PINNED_SHAPE_V12 = "99ccb1533c45496ee8dea137f284b506fec9b3f9e96f9a02f2e3fb19190685cc"

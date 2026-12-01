package nodellm.android

import com.google.gson.JsonParser
import nodellm.core.*
import nodellm.gateway.*
import java.io.File
import java.util.UUID

/** Corrupt only isolated test metadata, never the master's real library or presets. */
object ModelStorageSmoke {
    fun check(node:NodeRuntime):Map<String,Any> {
        val root=File(node.context.filesDir,"smoke/model-storage-${UUID.randomUUID()}")
        check(root.mkdirs());val registry=ModelRegistry(root);val presets=ModelPresets(root)
        val original=node.modelStorage.registry.list();val active=node.modelStorage.activeId()
        try {
            val file=File(root,"library.json").apply { writeText("{broken") }
            val weights=File(root,"model-${UUID.randomUUID()}.gguf").apply { writeText("preserved-test-file") }
            val id=UUID.randomUUID().toString();val preset=File(root,"$id.json").apply { writeText("null") }
            val repository=object:ModelRepository by node.control.modelRepository {
                override fun library():Map<String,Any?> = mapOf("models" to registry.list())
                override fun preset(id:String)=presets.get(id,ModelPreset())
            }
            val control=object:NodeControl by node.control { override val modelRepository=repository }
            val gateway=Gateway(node.keys,node.engine,admin=AdminRoutes(node.keys,node.engine,node.queuePolicy,node.toolPolicy,control))
            for(path in listOf("/api/admin/models","/api/admin/models/$id/preset")) {
                val reply=gateway.nativeDispatch(node.master,"GET",path,null)
                check(reply.status==503 && JsonParser.parseString(reply.body).asJsonObject["code"].asString=="MODEL_STORAGE_UNAVAILABLE")
                check(reply.body.contains("preserved") && !reply.body.contains(root.absolutePath))
            }
            check(file.readText()=="{broken" && preset.readText()=="null" && weights.readText()=="preserved-test-file")
            val fixture=LocalModel(UUID.randomUUID().toString(),weights.name,"Deletion fixture",weights.length(),"0".repeat(64),
                ModelDescriptor("llama","Fixture","Q4_K_M",listOf("text"),2048,weights.length()),0)
            file.writeText(com.google.gson.Gson().toJson(listOf(fixture)))
            val pending=File(root,"${weights.name}.deleting")
            check(weights.renameTo(pending));check(registry.list().single()==fixture && weights.exists() && !pending.exists())
            val refusing=ModelRegistry(root, { false });check(runCatching { refusing.remove(fixture.id) }.isFailure)
            check(refusing.list().single()==fixture && weights.exists())
            registry.remove(fixture.id);check(!weights.exists() && !pending.exists() && registry.list().isEmpty())
            check(node.modelStorage.registry.list()==original && node.modelStorage.activeId()==active)
            return mapOf("physicalWeightDeletion" to true,"deletionFailureAndRecovery" to true,"typedNative503" to true,"fixtureMetadataAndWeightsPreserved" to true,"realLibraryUnchanged" to true,"noInferenceOrModelSelection" to true)
        } finally { check(root.deleteRecursively());check(!root.exists()) }
    }
}

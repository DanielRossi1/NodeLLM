package nodellm.gateway

import nodellm.core.Identity
import nodellm.core.Role
import nodellm.core.Scopes
import java.io.File

/** HTTP quota classification is typed, never inferred from translated diagnostic text. */
fun attachmentQuotaChecks(root: File) {
    val store=AttachmentStore(File(root,"quota-language"),AttachmentLimits(fileBytes=4,userBytes=4,userFiles=1))
    val user=Identity("quota-user","quota-key",Role.USER,Scopes.user)
    run {
        val routes=AttachmentRoutes(Attachments(store,executor={ it.run() }))
        fun create(bytes: Long): Reply = routes.handle(user,"POST","/api/attachments","application/json",
            """{"name":"test.txt","bytes":$bytes}""".toByteArray())!!
        val tooLarge=create(5)
        check(tooLarge.status==413 && tooLarge.body.contains("ATTACHMENT_QUOTA") && tooLarge.body.contains("file exceeds"))
        check(create(4).status==201)
        val full=create(1)
        check(full.status==507 && full.body.contains("ATTACHMENT_QUOTA") && full.body.contains("storage is full"))
        check(create(5).status==413) // Per-file limit still wins when the user storage is also full.
    }
    check(AttachmentQuota("limite",AttachmentQuotaReason.STORAGE).reason==AttachmentQuotaReason.STORAGE)
    check(AttachmentQuota("quota",AttachmentQuotaReason.FILE_SIZE).reason==AttachmentQuotaReason.FILE_SIZE)
    // Prepared bytes retained on disk count against the same quota as originals.
    val disk=AttachmentStore(File(root,"quota-disk"),AttachmentLimits(fileBytes=100,userBytes=100,userFiles=10))
    val owner="quota-disk-user"
    val first=disk.create(owner,"a.png",10,null)
    disk.update(owner,first.id){ it.copy(state="READY") }
    val png=disk.preparedImage(owner,first.id);png.parentFile.mkdirs();png.writeBytes(ByteArray(200))
    check(runCatching { disk.create(owner,"b.png",10,null) }.exceptionOrNull() is AttachmentQuota) { "prepared bytes count against the user quota" }
}

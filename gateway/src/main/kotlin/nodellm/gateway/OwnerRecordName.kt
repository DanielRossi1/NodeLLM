package nodellm.gateway

import java.security.MessageDigest

/** The record name of one owner's JSON document: the lowercase hex SHA-256 of the user id, so no caller-supplied name reaches storage. */
internal fun ownerRecordName(user: String): String = MessageDigest.getInstance("SHA-256").digest(user.toByteArray())
    .joinToString("") { "%02x".format(it.toInt() and 255) } + ".json"

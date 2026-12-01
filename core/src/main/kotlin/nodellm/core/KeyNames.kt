package nodellm.core

import java.util.UUID

/** The display name is already used by a stored key; the master may attach the new key to that user instead. */
class ClientNameTaken(message: String, val existingUserId: String) : IllegalStateException(message)
/** `attachToUser` does not name an existing user with the requested display name. */
class ClientAttachRefused(message: String) : IllegalArgumentException(message)

/**
 * Identity rules for new keys. A key gets a random, stable userId, so two keys never share chats, runs or
 * jobs by accident. Sharing one userId is an explicit master choice: the same person on a second device.
 */
object KeyNames {
    const val MAX_LENGTH = 64

    /**
     * Returns the userId for a new key named [name]. [existing] holds (userId, display name) for every stored
     * record, revoked ones included, because their data remains until the record is forgotten.
     */
    fun userFor(name: String, attachToUser: String?, existing: List<Pair<String, String>>): String {
        val label = name.trim()
        require(label.isNotEmpty() && label.length <= MAX_LENGTH && label.lowercase() !in KeyStatus.reservedNames) { "Invalid key name." }
        val owners = existing.filter { it.second.equals(label, ignoreCase = true) }.map { it.first }.distinct()
        if (attachToUser == null) {
            if (owners.isNotEmpty()) throw ClientNameTaken("A key named \"$label\" already exists. Choose another name, or add this key as another key for the existing user.", owners.first())
            return UUID.randomUUID().toString()
        }
        if (attachToUser !in owners) throw ClientAttachRefused("attachToUser must name the existing user of a key called \"$label\".")
        return attachToUser
    }
}

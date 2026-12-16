package nodellm.gateway

import com.google.gson.JsonObject

/**
 * Kind of a chat: "text" or "image". A chosen kind (EXPLICIT marker) is kept for good. A derived kind (DERIVED marker, or no
 * marker on records saved before kinds) comes from the rows and only grows: an image exchange turns a text chat into an image
 * chat, and an image chat never returns to text. RULE stamps the derivation rule that last set a derived kind; a derived kind
 * stamped by an older rule is derived again once on read, so later reads only check the stamp.
 * Generated images are the only assistant attachments, so an assistant attachment or a pending image job marks an image
 * exchange; user attachments (images sent to a text model) do not. A settled stop or failure row counts only with its
 * imageNote marker; its wording counts as legacy evidence, for records derived under a rule before RULE_VERSION 3.
 */
internal object ChatKind {
    const val TEXT = "text"
    const val IMAGE = "image"
    private val kinds = setOf(TEXT, IMAGE)
    /** Header markers: EXPLICIT when the client chose the kind; DERIVED with RULE when it came from the rows. */
    const val EXPLICIT = "kindExplicit"
    const val DERIVED = "kindDerived"
    const val RULE = "kindRule"
    /** 1: attachments and pending jobs only. 2: a settled note's wording is image evidence too. 3: a note needs its imageNote marker. */
    const val RULE_VERSION = 3
    private val markers = listOf(EXPLICIT, DERIVED, RULE)

    /** A copy without the internal markers, for responses; the same record when it has none. */
    fun withoutMarkers(record: JsonObject): JsonObject = if (markers.none(record::has)) record else record.deepCopy().apply { markers.forEach { remove(it) } }

    fun validate(data: JsonObject) {
        if (data.has("kind")) require(HistoryFormat.text(data, "kind", 8) in kinds) { "Unknown chat kind" }
        if (data.has(EXPLICIT)) require(data.has("kind")) { "A chosen chat kind needs its kind" }
    }

    fun requested(value: String?): String = (value ?: TEXT).also { require(it in kinds) { "Unknown chat kind" } }

    /** The kind a client sent with a save: null when absent. A non-string value is a client error, never a stored kind. */
    fun requestedFrom(data: JsonObject): String? {
        val value = data.get("kind") ?: return null
        require(value.isJsonPrimitive && value.asJsonPrimitive.isString) { "Unknown chat kind" }
        return requested(value.asString)
    }

    /** Only a boolean true marks a chosen kind; a stored false (or any other value) is not a choice. */
    fun explicit(record: JsonObject): Boolean = flagged(record, EXPLICIT)

    /** A row of an image exchange: a pending job, a generated image, or a settled stop or failure carrying the image note marker. */
    fun isImageRow(row: JsonObject): Boolean =
        row.has("imageJob") || row.get("type")?.asString == "assistant" && (nonEmpty(row, "attachments") || nonEmpty(row, "attachmentNotes")) || flagged(row, "imageNote")

    /** Legacy evidence only: an image row, or a settled note recognised by its wording (records stamped before RULE_VERSION 3). */
    private fun isLegacyImageRow(row: JsonObject): Boolean = isImageRow(row) || isImageNote(row)

    /** A settled stop or failure row whose text is one of the image notes. */
    private fun isImageNote(row: JsonObject): Boolean {
        val type = row.get("type")?.asString
        val text = row.get("text")?.takeIf { it.isJsonPrimitive }?.asString
        return (type == "assistant" || type == "error") && text != null && text in ImageNotes.all
    }

    /** The derived kind of a chat: image when any row is an image exchange, text otherwise. */
    fun of(rows: Sequence<JsonObject>, evidence: (JsonObject) -> Boolean = ::isImageRow): String = if (rows.any(evidence)) IMAGE else TEXT

    /** A derived kind only grows: an image row turns a text chat into an image chat, and an image chat never returns to text. */
    fun grow(current: String?, rows: Sequence<JsonObject>, evidence: (JsonObject) -> Boolean = ::isImageRow): String =
        if (current == IMAGE || of(rows, evidence) == IMAGE) IMAGE else TEXT

    /** Sets the kind and its marker on a record. A derived kind is stamped with the current rule. */
    fun stamp(target: JsonObject, kind: String, explicit: Boolean) {
        markers.forEach { target.remove(it) }
        target.addProperty("kind", kind)
        if (explicit) target.addProperty(EXPLICIT, true) else { target.addProperty(DERIVED, true); target.addProperty(RULE, RULE_VERSION) }
    }

    /**
     * Sets the kind of a chat saved now. A stored explicit kind is kept. A stored derived kind (or one without a marker) grows
     * from the rows; it is first brought to the kind its own rows give under its rule. A new chat takes the requested kind as
     * explicit, otherwise the kind derived from its rows.
     */
    fun stampSaved(target: JsonObject, previous: JsonObject?, requested: String?, rows: Sequence<JsonObject>) {
        when {
            previous != null && explicit(previous) -> stamp(target, requested(previous.get("kind")?.asString), explicit = true)
            previous != null -> stamp(target, grow(priorKind(previous), rows), explicit = false)
            requested != null -> stamp(target, requested(requested), explicit = true)
            else -> stamp(target, of(rows), explicit = false)
        }
    }

    /** The kind a stored record had before this save; a record stamped before the current rule is derived again from its own messages. */
    private fun priorKind(previous: JsonObject): String? {
        val upgraded = refreshed(previous) { previous.get("messages")?.takeIf { it.isJsonArray }?.asJsonArray?.asSequence()?.map { it.asJsonObject } ?: emptySequence() }
        return (upgraded ?: previous).get("kind")?.takeIf { it.isJsonPrimitive }?.asString
    }

    /**
     * The record to write when its derived kind must be brought up to date, or null when it is current. Explicit kinds are never
     * changed. A derived kind without the current RULE stamp, including records saved before stamps, is derived again from the
     * rows (with legacy evidence) and stamped, so the rows are read once. Stamped records are not scanned again; later writes keep them current via [grow].
     */
    fun refreshed(record: JsonObject, rows: () -> Sequence<JsonObject>): JsonObject? {
        if (explicit(record) || record.has("kind") && (record.get(RULE)?.asInt ?: 0) >= RULE_VERSION) return null
        val current = record.get("kind")?.takeIf { it.isJsonPrimitive }?.asString
        return record.deepCopy().also { stamp(it, grow(current, rows(), ::isLegacyImageRow), explicit = false) }
    }

    /** A whole-record chat: the record gets its refreshed kind written back once, and the copy returned carries no markers. */
    fun ensureLegacy(record: JsonObject, write: (JsonObject) -> Unit): JsonObject {
        val upgraded = refreshed(record) { record.getAsJsonArray("messages").asSequence().map { it.asJsonObject } } ?: return withoutMarkers(record)
        // Best effort, on the read path: a failed write keeps the derived copy and the next read derives it again.
        runCatching { write(upgraded) }
        return withoutMarkers(upgraded)
    }

    private fun flagged(record: JsonObject, key: String): Boolean = record.get(key)?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
    private fun nonEmpty(row: JsonObject, key: String): Boolean = row.get(key)?.let { it.isJsonArray && it.asJsonArray.size() > 0 } == true
}

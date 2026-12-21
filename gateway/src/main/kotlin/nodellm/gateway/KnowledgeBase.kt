package nodellm.gateway

import nodellm.core.AtomicWrite
import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ln
private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

/**
 * Per-user document library: a private copy of each added document's extracted text (independent of chats and
 * attachments) and lexical BM25 search over passages, with document name and position for citations.
 */
class KnowledgeBase(private val root: File?, private val attachments: AttachmentStore?) {
    data class Document(val id: String, val name: String, val characters: Int, val addedAt: Long)
    data class Passage(val document: Document, val offset: Int, val text: String, val score: Double)
    private val gson = Gson()
    private val memory = mutableMapOf<String, MutableMap<String, Pair<Document, String>>>()
    private val passageCache = mutableMapOf<String, Pair<List<Triple<Document, Int, String>>, List<List<String>>>>()
    private fun folder(user: String) = root?.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it) })

    @Synchronized fun list(user: String): List<Document> {
        val dir = folder(user) ?: return memory[user]?.values?.map { it.first }?.sortedBy { it.addedAt } ?: emptyList()
        val index = File(dir, "index.json").takeIf { it.exists() } ?: return emptyList()
        if (!index.isFile || index.length() > MAX_INDEX_BYTES) throw KnowledgeIndexInvalid()
        return KnowledgeIndexInvalid.parse(index.readBytes())
    }
    /** Copies the prepared text of a READY document attachment owned by [user]. */
    @Synchronized fun add(user: String, attachment: String): Document {
        val store = attachments ?: throw IllegalStateException("Documents are unavailable")
        val meta = store.get(user, attachment) ?: throw IllegalArgumentException("Document unavailable")
        require(meta.kind == "document" && meta.state == "READY" && meta.reason == null) { "Only documents with extracted text can be added" }
        val text = store.prepared(user, attachment).readText()
        val documents = list(user)
        require(documents.size < MAX_DOCUMENTS) { "The library holds at most $MAX_DOCUMENTS documents; remove one first" }
        require(documents.sumOf { it.characters } + text.length <= MAX_CHARACTERS) { "The library holds at most 5 million characters of text" }
        val document = Document(UUID.randomUUID().toString(), meta.name.takeCodePoints(128), text.length, System.currentTimeMillis())
        val dir = folder(user)
        if (dir == null) memory.getOrPut(user) { mutableMapOf() }[document.id] = document to text
        else { val copy = File(dir, "${document.id}.txt"); atomic(copy, text.toByteArray())
            try { atomic(File(dir, "index.json"), gson.toJson(documents + document).toByteArray()) } catch (error: Exception) { copy.delete(); throw error } }
        return document
    }
    @Synchronized fun purge(user: String) {
        // Cached passages are cleared from every id that can be known: the index, the memory copy and the text files on disk,
        // so an invalid index cannot leave an erased user's text behind in the cache.
        val dir = folder(user)
        val ids = (runCatching { list(user) }.getOrDefault(emptyList()).map { it.id } + (memory[user]?.keys ?: emptySet()) +
            (dir?.listFiles()?.filter { it.name.endsWith(".txt") }?.map { it.name.removeSuffix(".txt") } ?: emptyList())).toSet()
        synchronized(passageCache) { ids.forEach { passageCache.remove(it) } }
        dir?.takeIf { it.exists() }?.let { check(it.deleteRecursively()) }; memory.remove(user)
    }
    @Synchronized fun remove(user: String, id: String): Boolean {
        UUID.fromString(id); val documents = list(user); if (documents.none { it.id == id }) return false
        val dir = folder(user) ?: run { synchronized(passageCache) { passageCache.remove(id) }; return memory[user]?.remove(id) != null }
        atomic(File(dir, "index.json"), gson.toJson(documents.filter { it.id != id }).toByteArray()); File(dir, "$id.txt").delete(); synchronized(passageCache) { passageCache.remove(id) }; return true
    }
    /** The stored text, or null when the copy is missing or unreadable (a damaged document: see [damaged]). */
    private fun text(user: String, document: Document): String? {
        val dir = folder(user) ?: return memory[user]?.get(document.id)?.second ?: ""
        return try { File(dir, "${document.id}.txt").takeIf { it.isFile }?.readText() } catch (_: java.io.IOException) { null }
    }
    /** Ids of listed documents whose text copy is missing or unreadable. The user can remove them and add the document again. */
    @Synchronized fun damaged(user: String): Set<String> = list(user).filter { text(user, it) == null }.map { it.id }.toSet()

    /** BM25 over ~700-character passages split at paragraph or sentence ends; best [limit] passages first. */
    fun search(user: String, query: String, limit: Int = 5, cancelled: () -> Boolean = { false }): List<Passage> {
        val terms = words(query).distinct().take(16); if (terms.isEmpty()) return emptyList()
        // Snapshot files under the library lock; passage splitting and BM25 must not block other users' list() calls.
        val texts = synchronized(this) { list(user).mapNotNull { document -> text(user, document)?.let { document to it }
            ?: run { System.err.println("NodeLLM knowledge document skipped: its text copy is missing or unreadable"); null } } }
        val passages = mutableListOf<Triple<Document, Int, String>>(); val tokens = mutableListOf<List<String>>()
        for ((document, text) in texts) {
            val cached = synchronized(passageCache) { passageCache[document.id] }
            if (cached != null) { passages += cached.first; tokens += cached.second }
            else {
                val split = split(text).map { Triple(document, it.first, it.second) }
                val tokenized = split.map { words(it.third) }
                synchronized(passageCache) { if (passageCache.size > 512) passageCache.clear(); passageCache[document.id] = split to tokenized }
                passages += split; tokens += tokenized
            }
        }
        if (passages.isEmpty()) return emptyList()
        val average = tokens.sumOf { it.size }.toDouble() / tokens.size
        val frequency = terms.associateWith { term -> tokens.count { term in it } }
        return passages.indices.mapNotNull { index ->
            check(!cancelled()) { "Search cancelled" }
            val counts = tokens[index].groupingBy { it }.eachCount()
            val score = terms.sumOf { term ->
                val tf = counts[term] ?: return@sumOf 0.0
                val idf = ln(1 + (passages.size - frequency.getValue(term) + 0.5) / (frequency.getValue(term) + 0.5))
                idf * tf * 2.2 / (tf + 1.2 * (0.25 + 0.75 * tokens[index].size / average))
            }
            if (score <= 0) null else Passage(passages[index].first, passages[index].second, passages[index].third, score)
        }.sortedByDescending { it.score }.take(limit)
    }

    private fun words(value: String) = ChatSearchTool.fold(value).split(NON_WORD).filter { it.length >= 2 }.map { stem(it) }
    /** Light suffix normalisation so inflected forms meet: studies/study, running/run, documents/document. Not semantic embeddings. */
    private fun stem(word: String): String = when {
        word.length > 4 && word.endsWith("ies") -> word.dropLast(3) + "y"
        word.length > 5 && word.endsWith("ing") -> word.dropLast(3)
        word.length > 4 && word.endsWith("ed") -> word.dropLast(2)
        word.length > 4 && word.endsWith("es") -> word.dropLast(2)
        word.length > 3 && word.endsWith("s") && !word.endsWith("ss") -> word.dropLast(1)
        else -> word
    }
    private fun atomic(target: File, bytes: ByteArray) {
        check(target.parentFile.isDirectory || target.parentFile.mkdirs())
        val partial = File(target.parentFile, "${target.name}.partial")
        AtomicWrite.write(target, bytes, "Could not save the document library", partial)
    }
    companion object {
        const val MAX_DOCUMENTS = 50; const val MAX_CHARACTERS = 5_000_000; internal const val MAX_INDEX_BYTES = 65_536L
        /** ~700-character passages; choose paragraph or sentence ends only when they occur past 300 characters. */
        internal fun split(text: String): List<Pair<Int, String>> {
            val result = mutableListOf<Pair<Int, String>>(); var start = 0
            while (start < text.length) {
                var end = minOf(text.length, start + 700)
                if (end < text.length) { val cut = lastBreak(text, end, start + 300); if (cut > start + 300) end = cut + 1 }
                result += start to text.substring(start, end).trim(); start = end
            }
            return result.filter { it.second.isNotBlank() }
        }
        /** Searches only (floor, end], the only range that can be selected by split's existing threshold. */
        private fun lastBreak(text: String, end: Int, floor: Int): Int {
            for (index in end downTo floor + 1) if (text.startsWith("\n\n", index) || text.startsWith(". ", index)) return index
            return -1
        }
    }
}

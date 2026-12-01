package nodellm.gateway

import com.google.gson.Gson
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Regression for unbounded passage splitting and the library-wide lock held during BM25 scoring. */
fun main() {
    fun reference(text: String): List<Pair<Int, String>> {
        val result = mutableListOf<Pair<Int, String>>(); var start = 0
        while (start < text.length) {
            var end = minOf(text.length, start + 700)
            if (end < text.length) { val cut = maxOf(text.lastIndexOf("\n\n", end), text.lastIndexOf(". ", end)); if (cut > start + 300) end = cut + 1 }
            result += start to text.substring(start, end).trim(); start = end
        }
        return result.filter { it.second.isNotBlank() }
    }
    val random = java.util.Random(36); val pieces = listOf("parola", "x", " ", ". ", "\n\n", "\n", ".", "  ", "è", "🙂")
    var cases = 0
    repeat(400) {
        val weights = IntArray(pieces.size) { random.nextInt(4) }; val text = StringBuilder(); val length = random.nextInt(6_000)
        while (text.length < length) { val i = random.nextInt(pieces.size); if (weights[i] > 0 || i == 0) text.append(pieces[i]) }
        check(KnowledgeBase.split(text.toString()) == reference(text.toString())) { "same passages: ${text.take(80)}" }; cases++
    }
    for (gap in listOf(299, 300, 301, 302, 699, 700, 701)) {
        val text = "a".repeat(gap) + ". " + "b".repeat(1_500) + "\n\n" + "c".repeat(900)
        check(KnowledgeBase.split(text) == reference(text)) { "floor/end boundary $gap" }; cases++
    }
    val root = Files.createTempDirectory("knowledge-scale").toFile()
    try {
        fun folder(user: String) = root.resolve(MessageDigest.getInstance("SHA-256").digest(user.toByteArray()).joinToString("") { "%02x".format(it) }).apply { mkdirs() }
        fun store(user: String, characters: Int) {
            val words = listOf("contratto", "canone", "clausola", "pagamento", "garanzia", "recesso"); val text = StringBuilder()
            while (text.length < characters - 20) text.append(words[random.nextInt(words.size)]).append(' ')
            val id = UUID.randomUUID().toString(); File(folder(user), "$id.txt").writeText(text.toString())
            File(folder(user), "index.json").writeText(Gson().toJson(listOf(KnowledgeBase.Document(id, "$user.txt", text.length, 1))))
        }
        store("small", 400_000); store("large", 1_600_000); store("other", 1_000)
        val library = KnowledgeBase(root, null)
        fun median(user: String) = (1..3).map { val start = System.nanoTime(); library.search(user, "canone pagamento"); (System.nanoTime() - start) / 1e6 }.sorted()[1]
        median("small"); val small = median("small"); val large = median("large")
        check(large / small < 8) { "search growth: 0.4M=${small}ms 1.6M=${large}ms" }
        val listed = CountDownLatch(1); var started = false
        library.search("large", "canone") {
            if (!started) { started = true; thread { library.list("other"); listed.countDown() } }
            if (listed.count > 0) check(listed.await(5, TimeUnit.SECONDS)) { "list() waited for BM25 scoring" }
            false
        }
        check(listed.count == 0L)
        println("Knowledge search checks passed: $cases split cases identical, 0.4M=${"%.0f".format(small)}ms " +
            "1.6M=${"%.0f".format(large)}ms (ratio ${"%.1f".format(large / small)}), list() unblocked")
    } finally { root.deleteRecursively() }
}

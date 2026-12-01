package nodellm.gateway

import kotlin.math.ln

/** Regression for suffix copying in long paragraphs. Chunk boundaries must remain byte-for-byte equivalent. */
fun main() {
    fun reference(text: String, size: Int): List<String> {
        val result = mutableListOf<String>(); val current = StringBuilder()
        for (paragraph in text.split(Regex("\n\\s*\n"))) {
            var rest = paragraph.trim()
            while (rest.length > size) {
                val cut = rest.lastIndexOf(' ', size).takeIf { it > size / 2 } ?: size
                if (current.isNotEmpty()) { result += current.toString(); current.clear() }
                result += rest.substring(0, cut).trim(); rest = rest.substring(cut).trim()
            }
            if (current.length + rest.length + 2 > size && current.isNotEmpty()) { result += current.toString(); current.clear() }
            if (rest.isNotEmpty()) current.append(if (current.isEmpty()) rest else "\n\n$rest")
        }
        if (current.isNotEmpty()) result += current.toString()
        return result
    }
    val random = java.util.Random(38); val pieces = listOf("parola", "contratto", "canone", "x", " ", "  ", "\n", "\n\n", "\n \n", "\t", "è", "🙂", " ")
    var cases = 0
    repeat(500) {
        val weights = IntArray(pieces.size) { random.nextInt(4) }; val text = StringBuilder(); val length = random.nextInt(8_000)
        while (text.length < length) { val i = random.nextInt(pieces.size); if (weights[i] > 0 || i == 0) text.append(pieces[i]) }
        val size = listOf(160, 161, 333, 800)[random.nextInt(4)]
        check(AttachmentContext.chunks(text.toString(), size).toList() == reference(text.toString(), size)) { "same chunks: ${text.take(80)}" }; cases++
    }
    for (offset in listOf(79, 80, 81, 159, 160, 161)) {
        val text = "a".repeat(offset) + " " + "b".repeat(1_000)
        check(AttachmentContext.chunks(text, 160).toList() == reference(text, 160)) { "window boundary $offset" }; cases++
    }
    val randomWords = listOf("contratto", "canone", "clausola", "pagamento")
    fun document(characters: Int) = buildString {
        var line = 0
        while (length < characters) { append(randomWords[random.nextInt(randomWords.size)]); line++; append(if (line % 12 == 0) "\n" else " ") }
    }
    fun median(text: String) = (1..3).map { val start = System.nanoTime(); AttachmentContext.select(text, "canone?", 6000); (System.nanoTime() - start) / 1e6 }.sorted()[1]
    val small = document(800_000); val large = document(3_200_000); median(small)
    val (a, b) = median(small) to median(large)
    check(b / a < 8) { "excerpt growth: 0.8M=${a}ms 3.2M=${b}ms" }
    println("Attachment chunk checks passed: $cases equivalent cases, 0.8M=${"%.0f".format(a)}ms " +
        "3.2M=${"%.0f".format(b)}ms (ratio ${"%.1f".format(b / a)})")
    fun referenceSelect(text: String, question: String, budget: Int): AttachmentContext.Excerpt {
        if (text.length <= budget) return AttachmentContext.Excerpt(text, false)
        val chunks = reference(text, (budget / 3).coerceIn(160, 800)); val stop = setOf("che", "per", "con", "una", "uno", "del", "della", "dei", "delle", "nel", "nella", "sono", "come", "cosa", "questo", "questa", "quale", "quali", "the", "and", "for", "with", "what", "this", "that", "from")
        fun terms(value: String) = Regex("[\\p{L}\\p{N}]{3,}").findAll(value.lowercase()).map { it.value }.filter { it !in stop }.toList()
        val query = terms(question).toSet(); val tokens = chunks.map { terms(it) }; val average = tokens.map { it.size }.average().coerceAtLeast(1.0)
        val frequency = query.associateWith { term -> tokens.count { term in it } }
        val scores = tokens.map { words -> query.sumOf { term -> val count = words.count { it == term }.toDouble()
            if (count == 0.0) 0.0 else ln(1 + (chunks.size - frequency.getValue(term) + 0.5) / (frequency.getValue(term) + 0.5)) * count * 2.2 / (count + 1.2 * (0.25 + 0.75 * words.size / average)) } }
        val chosen = sortedSetOf<Int>(); var used = 0
        for (index in chunks.indices.sortedWith(compareByDescending<Int> { scores[it] }.thenBy { it })) { val cost = chunks[index].length + 7; if (used + cost <= budget) { chosen += index; used += cost } }
        if (chosen.isEmpty()) return AttachmentContext.Excerpt(chunks[scores.indices.maxByOrNull { scores[it] }!!].take(budget), true)
        return AttachmentContext.Excerpt(chosen.joinToString("\n[…]\n") { chunks[it] }, true)
    }
    repeat(100) {
        val text = buildString { repeat(500) { append(pieces[random.nextInt(pieces.size)]) } }
        val budget = listOf(480, 999, 2_400)[random.nextInt(3)]
        check(AttachmentContext.select(text, "canone contratto", budget) == referenceSelect(text, "canone contratto", budget)) { "same selected excerpt" }
    }
}

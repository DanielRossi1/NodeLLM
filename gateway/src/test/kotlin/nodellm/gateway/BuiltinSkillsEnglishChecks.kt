package nodellm.gateway

import java.io.File

/** Packaged guides ship in English. A common Italian function word in any of them fails the host check. */
fun main() {
    val directory = File("node-skills/skills")
    val files = directory.listFiles { file -> file.extension == "md" || file.name == "index.txt" }.orEmpty()
    check(files.size >= 2) { "packaged guides not found in ${directory.path}" }
    val offending = files.flatMap { file ->
        val words = (" " + file.readText().lowercase().replace(Regex("[^\\p{L}\\p{N}']+"), " ") + " ")
        ITALIAN.filter { word -> words.contains(" $word ") }.map { word -> "${file.name}: $word" }
    }
    check(offending.isEmpty()) { "Non-English text in packaged guides: $offending" }
    println("Builtin skill English checks passed: ${files.size} packaged files, no Italian function words")
}

private val ITALIAN = listOf("il", "della", "delle", "che", "sono", "una", "gli", "nel", "dei", "non", "con", "questo", "questa", "anche", "come", "alla", "degli", "nella")

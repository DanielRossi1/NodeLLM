package nodellm.gateway

import nodellm.core.NodeInstructions
import java.io.File

/** The shipped harness replaces the packaged English guides; a common Italian function word in it fails the host check. */
fun main() {
    val packaged = File("node-skills/skills")
    check(packaged.listFiles { file -> file.extension == "md" || file.name == "index.txt" }.isNullOrEmpty()) { "packaged guide assets must not ship" }
    val words = " " + NodeInstructions.HARNESS.lowercase().replace(Regex("[^\\p{L}\\p{N}']+"), " ") + " "
    val offending = ITALIAN.filter { word -> words.contains(" $word ") }
    check(offending.isEmpty()) { "Non-English text in the harness: $offending" }
    println("Harness English checks passed: no packaged files, no Italian function words in system harness")
}

private val ITALIAN = listOf("il", "della", "delle", "che", "sono", "una", "gli", "nel", "dei", "non", "con", "questo", "questa", "anche", "come", "alla", "degli", "nella")

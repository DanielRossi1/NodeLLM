package nodellm.gateway

import nodellm.core.*

/** Kinds of work a request asks for or a final answer claims. A file kind is performed only by one of its tools. */
internal enum class WorkKind(val tools: Set<String>, val label: String) {
    RENAME(setOf(ProjectMoveTool.NAME), "rename or move"),
    CREATE(setOf(ProjectWriteTool.NAME), "create or write"),
    EDIT(setOf(ProjectEditTool.NAME, ProjectWriteTool.NAME), "edit"),
    /** Brings back a file that was deleted or changed: performed by a write or an edit, judged by the final project state. */
    RESTORE(setOf(ProjectEditTool.NAME, ProjectWriteTool.NAME), "restore"),
    DELETE(setOf(ProjectDeleteTool.NAME), "delete"),
    TESTS(setOf(CodeRunTool.NAME) + CodeRunTool.LEGACY.keys, "run tests");

    companion object {
        /** Kinds that change project files: a request can ask for them and an answer can claim them. */
        val FILE: Set<WorkKind> = setOf(RENAME, CREATE, EDIT, RESTORE, DELETE)
    }
}

/** A claim in a final answer: one sentence that states a finished action, with the paths and the test count it names. */
internal data class Claim(val kind: WorkKind, val paths: List<String>, val count: Int?)

/** Italian and English lexicon. Requests use infinitives or imperatives; answers use past participles with an auxiliary or a path. */
internal object ClaimLexicon {
    private val ASK: Map<WorkKind, Regex> = mapOf(
        WorkKind.RENAME to "rinomina|rinominare|sposta|spostare|rename|move",
        WorkKind.CREATE to "crea|creare|scrivi|scrivere|salva|salvare|create|write|save",
        WorkKind.EDIT to "modifica|modificare|correggi|correggere|aggiorna|aggiornare|implementa|implementare|aggiungi|aggiungere|edit|change|update|fix|implement|add",
        WorkKind.RESTORE to "ripristina|ripristinare|recupera|recuperare|restore|recover|revert",
        WorkKind.DELETE to "elimina|eliminare|cancella|cancellare|delete|remove",
    ).mapValues { words(it.value) }
    private val PARTICIPLE: Map<WorkKind, Regex> = mapOf(
        WorkKind.RENAME to "rinominat[oa]|spostat[oa]|renamed|moved",
        WorkKind.CREATE to "creat[oa]|scritt[oa]|salvat[oa]|created|written|saved|wrote",
        WorkKind.EDIT to "modificat[oa]|aggiornat[oa]|corrett[oa]|aggiunt[oa]|edited|modified|updated|fixed|added",
        WorkKind.RESTORE to "ripristinat[oa]|recuperat[oa]|restored|recovered|reverted",
        WorkKind.DELETE to "eliminat[oa]|cancellat[oa]|rimoss[oa]|deleted|removed",
    ).mapValues { words(it.value) }
    /** Auxiliaries of a finished action; the capital "I" is the English pronoun only, never the Italian article "i". */
    private val AUX = Regex("(?i)(?<!\\p{L})(?:ho|hai|ha|abbiamo|avete|hanno|sono stat[ie]|è stat[oa]|i've|i have|we've|we have|we|has been|have been|was|were)(?!\\p{L})|(?<!\\p{L})(?-i:I)(?!\\p{L})")
    private val NEGATION = Regex("(?i)(?<!\\p{L})(?:non|not|never|mai|nessun[oa]?|cannot|didn't|couldn't|don't|won't)(?!\\p{L})")
    /** A relative path with a letter extension, such as utils.py or src/app.kt; numbers like 5.5 are not paths. */
    /** Relative path of a project file, as the request or the answer names it. */
    internal val PATH = Regex("(?<![\\p{L}\\p{N}_./-])(?:[\\p{L}\\p{N}_-]+/)*[\\p{L}_][\\p{L}\\p{N}_-]*\\.\\p{L}[\\p{L}\\p{N}]{0,7}(?![\\p{L}\\p{N}_])")
    /** Test run requested by a verb and the word test(s); a file named test_x.py is not a noun. */
    private val TEST_VERB = words("esegui|eseguire|lancia|lanciare|avvia|avviare|prova|provare|run|execute")
    private val TEST_NOUN = Regex("(?i)(?<![\\p{L}_./-])tests?(?![\\p{L}\\p{N}_]|\\.\\p{L})")
    /** Asks how to run something ("come eseguo", "spiega come lanciare", "how do I run"): such a phrase requests no run. */
    private val ASKS_HOW = Regex("(?i)(?<!\\p{L})(?:spiega(?:mi)?\\s+come|come|how\\s+(?:do|can|should)\\s+(?:i|we|you)|how\\s+to)\\s+" +
        "(?:(?:posso|devo|puoi|possiamo|si|faccio|a|the|i|to|can|should|we|you)\\s+){0,3}(?:(?:eseg|lanc)\\p{L}*|run|execute)(?!\\p{L})")
    /** A whole request that is a question starting with "come" or "how": it asks, it does not order. */
    private val QUESTION_HOW = Regex("(?i)(?:come|how)(?!\\p{L})[\\s\\S]*\\?")
    private val COUNT = Regex("(?i)(\\d+)\\s+(?:tests?\\s+)?(?:passed|passing|passati|superati)")
    /** Passed count a sentence claims: "4/4", "4 su 4", "tutti i 4 test", "4 test passati" or "all 4 tests". */
    private val CLAIM_COUNT = Regex("(?i)(?<![\\p{L}\\p{N}])(\\d+)(?:\\s*(?:/|su|of)\\s*\\d+(?![\\p{L}\\p{N}])|" +
        "\\s+(?:tests?\\s+)?(?:passed|passing|pass|passati|superati|passano)(?!\\p{L})|\\s+tests?(?!\\p{L}))")
    private val ANNOUNCED = Regex("(?i)(?<!\\p{L})(let me|let's|i'll|i will|going to|iniziamo|procedo|userò|useremo|usiamo|usando|using|chiamo|" +
        "ora (creo|scrivo|modifico|sposto|rinomino|eseguo|lancio))(?!\\p{L})")
    private val SENTENCE = Regex("(?<=[.!?])\\s+|\\n+|;")

    /** True when [text] names the kind of work with one of its request words (rinomina, delete, ...). */
    fun asks(kind: WorkKind, text: String): Boolean = ASK.getValue(kind).containsMatchIn(text)

    /** File kinds a request asks for, or a finished-sounding answer announces by its words or by a tool name. */
    fun wanted(request: String, signal: String): Set<WorkKind> {
        val orders = orderText(request)
        val requested = WorkKind.FILE.filter { ASK.getValue(it).containsMatchIn(request) } +
            listOfNotNull(WorkKind.TESTS.takeIf { TEST_VERB.containsMatchIn(orders) && TEST_NOUN.containsMatchIn(orders) })
        val announced = if (ANNOUNCED.containsMatchIn(signal)) WorkKind.FILE.filter { ASK.getValue(it).containsMatchIn(signal) } else emptyList()
        // RESTORE shares its tools with EDIT and CREATE: a tool name in the answer must not add a restore claim on its own.
        val mentioned = (WorkKind.FILE - WorkKind.RESTORE).filter { kind -> kind.tools.any { named(it, signal) } }
        return (requested + announced + mentioned).toSet()
    }

    /** The request without its how-to-run phrases; a question about how to run tests yields no order to run them. */
    private fun orderText(request: String): String =
        if (QUESTION_HOW.matches(request.trim())) "" else ASKS_HOW.replace(request, " ")

    /** Claims of the visible answer, one sentence at a time. A negated sentence claims nothing; future plans have no auxiliary. */
    fun claims(text: String): List<Claim> = claimSentences(text).map { it.second }

    /** Each claim with the sentence it came from, so a contradicted sentence can be marked in the answer. */
    fun claimSentences(text: String): List<Pair<String, Claim>> =
        text.split(SENTENCE).map { it.trim() }.filter { it.isNotEmpty() }.flatMap { sentence -> sentenceClaims(sentence).map { sentence to it } }

    private fun sentenceClaims(sentence: String): List<Claim> {
        if (NEGATION.containsMatchIn(sentence)) return emptyList()
        val paths = PATH.findAll(sentence).map { it.value }.toList()
        val aux = AUX.containsMatchIn(sentence)
        val kinds = WorkKind.FILE.filter { PARTICIPLE.getValue(it).containsMatchIn(sentence) && (aux || paths.isNotEmpty()) }
        // Several kinds in one sentence cannot be tied to paths: each of them is then checked by kind only.
        val files = kinds.map { Claim(it, if (kinds.size == 1) paths else emptyList(), null) }
        val tests = Claim(WorkKind.TESTS, emptyList(), claimCount(sentence)).takeIf {
            ClaimTestLexicon.claimsPassed(sentence) && !ClaimTestLexicon.FUTURE.containsMatchIn(sentence) }
        return files + listOfNotNull(tests)
    }

    /** The last "N passed" count of a run output, or null when the output reports none. */
    fun countIn(text: String): Int? = COUNT.findAll(text).lastOrNull()?.groupValues?.get(1)?.toIntOrNull()

    /** The passed count a test claim states, or null when the sentence states none. */
    fun claimCount(sentence: String): Int? = CLAIM_COUNT.find(sentence)?.groupValues?.get(1)?.toIntOrNull()

    private fun words(alternatives: String) = Regex("(?i)(?<!\\p{L})(?:$alternatives)(?!\\p{L})")

    /** A tool is named by its full id, or by its action part when that contains an underscore (move_file). */
    private fun named(tool: String, text: String): Boolean = text.contains(tool) || (tool.contains('_') && text.contains(tool.substringAfter('.')))
}

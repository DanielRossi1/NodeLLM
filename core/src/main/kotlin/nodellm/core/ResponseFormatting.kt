package nodellm.core

/** Presentation conventions only: content never acquires permission to execute. */
object ResponseFormatting {
    const val CONTEXT = "Prose outside code fences. Code goes in fenced blocks labeled with its language; JSON or CSV in their own labeled blocks. " +
        "LaTeX the user copies goes in latex or tex fences; typeset formulas with \\( ... \\) or \\[ ... \\]. " +
        "Markdown lists, tables and quotes where useful. Displayed code is never executed.\n" + VisualFormatting.POINTER
}

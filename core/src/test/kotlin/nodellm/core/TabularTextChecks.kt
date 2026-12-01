package nodellm.core

/** Regression (25 November, phone): three code-like lines in a model reply were read as a table, so data tools were offered. */
fun main() {
    val asserts = "assert somma([1, 2, 3]) == 6\nassert somma([4, 5]) == 9\nassert somma([]) == 0"
    check(!TabularText.present(asserts)) { "three assert lines are code, not a table" }
    check(!TabularText.present("Ecco:\n```python\nprint(f(1, 2))\nprint(f(3, 4))\nprint(f(5, 6))\n```\nFine.")) { "fenced code is not a table" }
    check(!TabularText.present("x = (1, 2)\ny = (3, 4)\nz = (5, 6)")) { "assignments are code" }
    check(TabularText.present("anno,valore\n2024,10\n2025,12\n2026,15")) { "a real CSV is tabular" }
    check(TabularText.present("| mese | ricavi |\n|---|---|\n| gen | 10 |")) { "a Markdown table is tabular" }
    check(TabularText.present("name,amount\n\"Smith, Jo\",12\n\"Li\",8\n\"A, B\",5")) { "quoted CSV is tabular" }
    check(!TabularText.present("Il prezzo è 3, poi 4.\nCiao, ciao, ciao.\nUn solo, due.")) { "prose with commas is not a table" }
    println("Tabular text checks passed: code, fenced blocks and prose are not tables; CSV and Markdown tables are")
}

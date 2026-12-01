package nodellm.gateway

fun main() {
    check(CsvTool.parse("\uFEFFname,amount\r\n\"Smith, Jo\",12\r\n\r\n\"A\"\"B\",8\r\n",',')==listOf(listOf("name","amount"),listOf("Smith, Jo","12"),listOf("A\"B","8")))
    check(CsvTool.parse("\"line1\nline2\";7\n;\n\"\";",';')==listOf(listOf("line1\nline2","7"),listOf("",""),listOf("","")))
    check(CsvTool.parse("a\tb\n1\t2",'\t')==listOf(listOf("a","b"),listOf("1","2")))
    for(text in listOf("\"unclosed","bad\"quote,1","\"closed\"bad,1","x,".repeat(65),"x\n".repeat(257)))check(runCatching { CsvTool.parse(text,',') }.isFailure)
    val output=CsvTool.execute(mapOf("text" to "name,amount\n\"Smith, Jo\",12\nLi,8\n\"A, B\",5","delimiter" to ","))
    check("Smith, Jo" in output.output && "\"rowCount\":4" in output.output && output.metadata["codeExecuted"]==false)
    check(runCatching { CsvTool.execute(mapOf("text" to "x".repeat(16385),"delimiter" to ",")) }.isFailure)
    check(runCatching { CsvTool.execute(mapOf("text" to (1..256).joinToString("\n") { "long-value-long-value,$it" },"delimiter" to ",")) }.isFailure)
    println("CSV tool passed: quoted commas/newlines/escapes, CRLF/BOM, empty rows, strict malformed input and row/column/byte bounds")
}

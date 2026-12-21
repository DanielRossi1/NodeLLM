package nodellm.gateway

import nodellm.core.ModelTool

/** Bounded RFC-style CSV reader for data already supplied by the requester; no file or network access. */
object CsvTool {
    const val NAME="data.csv"
    val definition=ToolDefinition(NAME,"Parse CSV",true,"Parses quoted CSV into rows, without executing code or accessing files")
    val schema=ModelTool(NAME,"Parse CSV text before analysing it: quoted delimiters, escaped quotes, multiline fields and CRLF. Returns rows as JSON; the first row is not a header. Limits: 16 KiB input, 256 rows, 64 columns, 4096-character result; comma, semicolon or tab.",
        "text","CSV text, at most 16 KiB.",listOf("delimiter" to "Exactly one delimiter: comma, semicolon or tab."), types = mapOf("delimiter" to nodellm.core.ArgumentType.Choice(listOf(",", ";", "\t"))))
    fun validate(arguments: Map<String,String>) {
        ArgumentRules.keys(arguments, setOf("text","delimiter"))
        ArgumentRules.bytes("text", arguments.getValue("text"), 16384, "Pass a smaller extract of the CSV.", min = 1)
        require(arguments.getValue("delimiter") in setOf(",",";","\t")) { "Choose comma, semicolon or tab" }
    }
    fun execute(arguments: Map<String,String>): ToolExecution {
        validate(arguments)
        val rows=parse(arguments.getValue("text"),arguments.getValue("delimiter").single())
        val output=ModelJson.write(mapOf("rows" to rows,"rowCount" to rows.size,"columnCounts" to rows.map { it.size },"headerInferred" to false))
        require(output.length<=ToolText.MODEL_CHARACTERS) { "Parsed CSV exceeds the 4096-character model result limit; provide a smaller extract" }
        return ToolExecution(output,metadata=mapOf("contentTrusted" to false,"codeExecuted" to false))
    }
    internal fun parse(input: String,delimiter: Char): List<List<String>> {
        val text=input.removePrefix("\uFEFF");val rows=mutableListOf<List<String>>();var row=mutableListOf<String>()
        val field=StringBuilder();var quoted=false;var closed=false;var index=0;var touched=false
        fun cell(){require(row.size<64) { "CSV exceeds 64 columns" };row+=field.toString();field.setLength(0);closed=false}
        fun line(){if(touched||row.isNotEmpty()||field.isNotEmpty()){cell();require(rows.size<256) { "CSV exceeds 256 rows" };rows+=row.toList()};row=mutableListOf();touched=false}
        while(index<text.length){
            val char=text[index++]
            if(quoted){
                if(char=='"'){if(index<text.length&&text[index]=='"'){field.append('"');index++}else{quoted=false;closed=true}}
                else field.append(char)
                continue
            }
            when(char){
                '"'->{require(field.isEmpty()&&!closed) { "Unexpected quote in CSV field" };quoted=true;touched=true}
                delimiter->{cell();touched=true}
                '\r','\n'->{if(char=='\r'&&index<text.length&&text[index]=='\n')index++;line()}
                else->{require(!closed) { "Unexpected characters after a quoted CSV field" };field.append(char);touched=true}
            }
        }
        require(!quoted) { "Unclosed quoted CSV field" };line();return rows
    }
}

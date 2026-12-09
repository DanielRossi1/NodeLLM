package nodellm.gateway
private val OFFSET = Regex("[0-9]{1,7}")

/** Serialized pages fit the orchestrator's delivery limit, including JSON escaping and metadata. */
object ToolText {
    const val MODEL_CHARACTERS=4096
    private val gson=ModelJson.gson
    fun offset(arguments: Map<String,String>): Int {
        val value=arguments["offset"] ?: "0"
        require(value.matches(OFFSET)) { "Use a decimal character offset, starting at 0" }
        return value.toInt()
    }
    fun page(content: String,offset: Int,total: Int,fields: Map<String,Any> = emptyMap(), limit: Int = MODEL_CHARACTERS): String {
        require(offset in 0..total && content.length<=total-offset)
        fun prefix(size: Int)=content.take(size).let { if(it.lastOrNull()?.isHighSurrogate()==true)it.dropLast(1) else it }
        fun render(size: Int): String {
            val text=prefix(size);val next=offset+text.length
            return gson.toJson(fields+mapOf("offset" to offset,"nextOffset" to if(next<total)next else null,
                "totalCharacters" to total,"text" to text,"contentTrusted" to false))
        }
        var low=0;var high=content.length
        require(render(0).length<=limit) { "Text metadata exceeds the model result limit" }
        while(low<high){val middle=(low+high+1)/2;if(render(middle).length<=limit)low=middle else high=middle-1}
        check(offset==total || prefix(low).isNotEmpty()) { "No readable text fits the model result limit" }
        return render(low)
    }
    /** A text cut to [limit] characters that keeps its start and its end, where errors and summaries usually are. */
    fun headAndTail(text: String, limit: Int = MODEL_CHARACTERS): String {
        if (text.length <= limit) return text
        val marker = "\n[... middle omitted ...]\n"
        val room = limit - marker.length
        val head = text.take(room / 2).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it }
        val tail = text.takeLast(room - room / 2).let { if (it.firstOrNull()?.isLowSurrogate() == true) it.drop(1) else it }
        return head + marker + tail
    }
    fun slice(text: String,offset: Int,fields: Map<String,Any> = emptyMap()): String {
        require(offset in 0..text.length) { "Offset exceeds the text length" }
        return page(text.substring(offset,minOf(text.length,offset+4000)),offset,text.length,fields)
    }
}

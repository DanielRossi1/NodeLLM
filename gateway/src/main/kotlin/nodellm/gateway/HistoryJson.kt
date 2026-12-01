package nodellm.gateway

import com.google.gson.*
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.StringReader

/** Strict JSON (including duplicate-key rejection) for an untrusted portable backup. */
internal object HistoryJson {
    fun parse(text: String): JsonObject {
        require(text.toByteArray().size<=HistoryFormat.MAX_BYTES)
        val reader=JsonReader(StringReader(text));reader.isLenient=false
        val result=element(reader,0);require(reader.peek()==JsonToken.END_DOCUMENT&&result.isJsonObject)
        return result.asJsonObject
    }
    private fun element(reader: JsonReader,depth: Int): JsonElement {
        require(depth<=24)
        return when(reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JsonObject().apply {
                reader.beginObject();while(reader.hasNext()) { val key=reader.nextName();require(!has(key)&&key.length<=160);add(key,element(reader,depth+1)) };reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JsonArray().apply {
                reader.beginArray();while(reader.hasNext()) { require(size()<4096);add(element(reader,depth+1)) };reader.endArray()
            }
            JsonToken.STRING -> JsonPrimitive(reader.nextString().also { value ->
                require(value.length<=128000)
                value.forEachIndexed { index,char ->
                    if(char.isHighSurrogate())require(index+1<value.length&&value[index+1].isLowSurrogate())
                    if(char.isLowSurrogate())require(index>0&&value[index-1].isHighSurrogate())
                }
            })
            JsonToken.NUMBER -> JsonPrimitive(reader.nextString().also { require(it.length<=32) }.toBigDecimal())
            JsonToken.BOOLEAN -> JsonPrimitive(reader.nextBoolean())
            else -> throw IllegalArgumentException("Invalid JSON value")
        }
    }
}

import com.google.gson.Gson
import fi.iki.elonen.NanoHTTPD
import nodellm.android.AndroidServer
import nodellm.android.NodeRuntime
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.SocketException
import java.lang.reflect.InvocationTargetException

/** Runs the raw requests through NanoHTTPD; "unread" counts the bytes left on the input after the first reply. */
internal fun connection(server:AndroidServer,raw:String):Map<String,Any> {
    val wire=ByteArrayOutputStream();val input=raw.byteInputStream();var unread=0
    val type=Class.forName("fi.iki.elonen.NanoHTTPD\$HTTPSession")
    val constructor=type.getDeclaredConstructor(NanoHTTPD::class.java,NanoHTTPD.TempFileManager::class.java,
        java.io.InputStream::class.java,java.io.OutputStream::class.java,InetAddress::class.java)
    constructor.isAccessible=true
    val session=constructor.newInstance(server,NanoHTTPD.DefaultTempFileManager(),input,wire,InetAddress.getLoopbackAddress())
    val execute=type.getMethod("execute");execute.isAccessible=true
    for(round in 1..5){
        val closed=try{execute.invoke(session);false}catch(e:InvocationTargetException){if(e.cause is SocketException)true else throw e}
        if(round==1)unread=input.available()
        if(closed)break
    }
    val text=wire.toString(Charsets.ISO_8859_1.name())
    return mapOf("statuses" to Regex("HTTP/1\\.1 \\d{3}").findAll(text).map {it.value}.toList(),
        "closed" to text.lowercase().contains("connection: close"), "unread" to unread)
}
fun keepAliveChecks(){
    val server=AndroidServer(NodeRuntime());val rows=linkedMapOf<String,Any>()
    try{
        val host="127.0.0.1:${server.listeningPort}";val auth="Host: $host\r\nAuthorization: Bearer ok"
        val next="GET /api/status HTTP/1.1\r\n$auth\r\n\r\n"
        fun request(method:String,path:String,headers:String,body:String,length:String=body.toByteArray().size.toString())=
            "$method $path HTTP/1.1\r\n$headers\r\nContent-Length: $length\r\n\r\n$body"
        fun checkCase(name:String,raw:String,statuses:List<Int>,closed:Boolean){
            val actual=connection(server,raw);val expected=statuses.map {"HTTP/1.1 $it"}
            rows[name]=actual+mapOf("passed" to (actual["statuses"]==expected&&actual["closed"]==closed),"expected" to expected)
        }
        checkCase("unauthenticated",request("POST","/api/jobs","Host: $host",next),listOf(401),true)
        checkCase("encoded-api-prefix-decoded",request("POST","/%61pi/jobs","Host: $host",next),listOf(401),true)
        checkCase("host",request("POST","/api/jobs","Host: evil.invalid:1",next),listOf(403),true)
        checkCase("origin",request("POST","/api/jobs","Host: $host\r\nOrigin: https://evil.invalid",next),listOf(403),true)
        checkCase("static-method",request("PUT","/index.html","Host: $host",next),listOf(404),true)
        checkCase("missing-static",request("GET","/missing","Host: $host",next),listOf(404),true)
        checkCase("successful-static-with-body",request("GET","/index.html","Host: $host",next),listOf(200),true)
        checkCase("oversized",request("POST","/api/jobs",auth,"x".repeat(70_000)),listOf(413),true)
        val chunk="/api/attachments/00000000-0000-0000-0000-000000000000/content/0"
        val json="Content-Type: application/json"; val raw="Content-Type: application/octet-stream"
        checkCase("chunk-json-96k-accepted",request("PUT",chunk,auth+"\r\n"+json,"{\"base64\":\"${"A".repeat(96*1024)}\"}"),listOf(200),false)
        checkCase("chunk-json-200k-too-large",request("PUT",chunk,auth+"\r\n"+json,"{\"base64\":\"${"A".repeat(200*1024)}\"}"),listOf(413),true)
        checkCase("chunk-raw-1mib-accepted",request("PUT",chunk,auth+"\r\n"+raw,"A".repeat(1 shl 20)),listOf(200),false)
        checkCase("chunk-raw-1mib-plus-1-too-large",request("PUT",chunk,auth+"\r\n"+raw,"A".repeat((1 shl 20)+1)),listOf(413),true)
        checkCase("transfer-encoding",request("POST","/api/jobs",auth+"\r\nTransfer-Encoding: chunked",next),listOf(400),true)
        checkCase("invalid-length",request("POST","/api/jobs",auth,next,"invalid"),listOf(400),true)
        checkCase("negative-length",request("POST","/api/jobs",auth,next,"-1"),listOf(400),true)
        checkCase("fully-read",request("POST","/api/jobs",auth,"{}")+next,listOf(200,200),false)
        checkCase("bodiless-rejected","GET /api/status HTTP/1.1\r\nHost: $host\r\n\r\n"+next,listOf(401,200),false)
        checkCase("zero-body-rejected",request("POST","/api/jobs","Host: $host","")+next,listOf(401,200),false)
        checkCase("successful-static-bodiless","GET /index.html HTTP/1.1\r\nHost: $host\r\n\r\n"+next,listOf(200,200),false)
        check(rows.values.all {(it as Map<*,*>)["passed"]==true}) { Gson().toJson(rows) }
        println("Keep-alive checks passed: 19 cases, over-limit bodies get 413 and close, unread bodies close; fully read or absent bodies preserve framing")
    }finally{server.stop()}
}

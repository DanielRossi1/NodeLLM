package nodellm.gateway

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.Locale
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Public HTTPS only, pinned to the validated DNS answer. No credentials, cookies or private-network access. */
class PublicHttps {
    data class Response(val url: String,val status: Int,val headers: Map<String,String>,val body: ByteArray)
    /** With [follow] false a redirect is returned as is, so a caller that owns the page address can navigate each hop itself. */
    fun get(url: String,cancelled: ()->Boolean = {false},follow: Boolean = true,headers: Map<String,String> = emptyMap()): Response {
        require(headers.all { (name,value) -> name.matches(Regex("[A-Za-z0-9-]{1,64}")) && value.length<=2048 && value.none { it<' ' } }) { "Invalid request header" }
        val extra=headers.entries.joinToString("") { "${it.key}: ${it.value}\r\n" }
        var current=url
        val deadline=System.nanoTime()+20_000_000_000L
        repeat(4) {
            check(!cancelled() && System.nanoTime()<deadline) { "Web request cancelled or timed out" }
            val uri=validate(current);val host=uri.host;val addresses=InetAddress.getAllByName(host)
            require(addresses.isNotEmpty() && addresses.all(::publicAddress)) { "Private or reserved network destinations are unavailable" }
            val raw=Socket()
            val response=try {
                raw.connect(InetSocketAddress(addresses.first(),443),5000);raw.soTimeout=5000
                ((SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw,host,443,true) as SSLSocket).use { socket ->
                    socket.soTimeout=5000
                    socket.sslParameters=socket.sslParameters.apply { endpointIdentificationAlgorithm="HTTPS";if(!host.contains(':')&&!host.matches(Regex("[0-9.]+")))serverNames=listOf(SNIHostName(host)) }
                    socket.startHandshake()
                    val target=(uri.rawPath?.ifEmpty { "/" } ?: "/")+(uri.rawQuery?.let { "?$it" } ?: "")
                    socket.outputStream.write(("GET $target HTTP/1.1\r\nHost: $host\r\nUser-Agent: NodeLLM/0.1\r\nAccept: text/html,application/xhtml+xml,text/plain,application/json\r\nAccept-Encoding: identity\r\n${extra}Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII));socket.outputStream.flush()
                    read(socket.inputStream,current) { cancelled() || System.nanoTime()>=deadline }
                }
            } finally { raw.close() }
            if(!follow || response.status !in setOf(301,302,303,307,308))return response
            current=uri.resolve(response.headers["location"] ?: error("Redirect has no destination")).toString()
        }
        error("Too many web redirects")
    }
    companion object {
        const val MAXIMUM_BYTES=4*1024*1024
        fun validate(url: String): URI {
            require(url.length in 1..2048 && url.none { it<=' ' || it=='\\' }) { "Use a public HTTPS URL" }
            val uri=URI(url)
            require(uri.scheme=="https" && !uri.host.isNullOrBlank() && uri.userInfo==null && uri.port in setOf(-1,443)) { "Only public HTTPS pages on port 443 are supported" }
            return uri
        }
        fun publicAddress(address: InetAddress): Boolean {
            if(address.isAnyLocalAddress||address.isLoopbackAddress||address.isSiteLocalAddress||address.isLinkLocalAddress||address.isMulticastAddress)return false
            val b=address.address.map { it.toInt() and 255 }
            return if(b.size==4) !(b[0]==0||b[0]>=224||b[0]==100&&b[1] in 64..127||b[0]==192&&b[1]==0||b[0]==198&&b[1] in 18..19||b[0]==198&&b[1]==51&&b[2]==100||b[0]==203&&b[1]==0&&b[2]==113)
                else (b[0] and 0xe0)==0x20 && !(b[0]==0x20 && (b[1]==2 || b[1]==1 && (b[2]==0 && b[3]<32 || b[2]==13&&b[3]==184)))
        }
        internal fun read(input: InputStream,url: String,cancelled: ()->Boolean): Response {
            var headerBytes=0
            fun line(): String {
                val bytes=ByteArrayOutputStream()
                while(true){check(!cancelled()) { "Web request cancelled or timed out" };val byte=input.read();check(byte>=0) { "Incomplete web response" };check(++headerBytes<=32768) { "Web headers exceed 32 KiB" };if(byte==10)break;bytes.write(byte)}
                return bytes.toString("ISO-8859-1").removeSuffix("\r")
            }
            val status=line().split(' ');require(status.size>=2 && status[0].startsWith("HTTP/1."));val code=status[1].toInt()
            val headers=linkedMapOf<String,String>()
            while(true){val line=line();if(line.isEmpty())break;val pair=line.split(':',limit=2);require(pair.size==2);val name=pair[0].lowercase(Locale.ROOT);require(name !in headers || name !in setOf("content-length","transfer-encoding","location"));headers[name]=pair[1].trim()}
            if(code in setOf(301,302,303,307,308))return Response(url,code,headers,byteArrayOf())
            require(headers["content-encoding"].orEmpty() in setOf("","identity")) { "Unsupported web compression" }
            val output=ByteArrayOutputStream();val buffer=ByteArray(4096)
            fun block(length: Long){require(length in 0..MAXIMUM_BYTES.toLong() && length+output.size()<=MAXIMUM_BYTES) { "Web page exceeds 4 MiB" };var left=length;while(left>0){check(!cancelled()) { "Web request cancelled or timed out" };val n=input.read(buffer,0,minOf(left,buffer.size.toLong()).toInt());check(n>0) { "Incomplete web body" };output.write(buffer,0,n);left-=n}}
            val encoding=headers["transfer-encoding"]?.lowercase(Locale.ROOT)
            when {
                encoding!=null -> {require(encoding=="chunked");while(true){val size=line().substringBefore(';').trim().toLong(16);if(size==0L){while(line().isNotEmpty()){};break};block(size);require(line().isEmpty())}}
                headers["content-length"]!=null -> block(headers.getValue("content-length").toLong())
                else -> while(true){check(!cancelled()) { "Web request cancelled or timed out" };val n=input.read(buffer);if(n<0)break;check(output.size()+n<=MAXIMUM_BYTES) { "Web page exceeds 4 MiB" };output.write(buffer,0,n)}
            }
            return Response(url,code,headers,output.toByteArray())
        }
    }
}

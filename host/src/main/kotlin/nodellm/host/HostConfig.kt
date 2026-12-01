package nodellm.host

import java.nio.file.Path
import java.nio.file.Paths

data class HostConfig(val root: Path, val port: Int, val bind: String) {
    companion object {
        fun parse(arguments: Array<String>): HostConfig {
            require(arguments.size % 2 == 0) { "Options require values" }
            val values = arguments.toList().chunked(2).associate { it[0] to it[1] }
            require(values.keys.all { it in setOf("--root", "--port", "--bind") })
            val root = Paths.get(values["--root"] ?: ".").toAbsolutePath().normalize()
            val port = (values["--port"] ?: "0").toInt()
            require(port in 0..65535)
            return HostConfig(root, port, values["--bind"] ?: "127.0.0.1")
        }
    }
}

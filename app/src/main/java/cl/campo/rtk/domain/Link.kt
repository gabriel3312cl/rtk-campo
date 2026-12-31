package cl.campo.rtk.domain

import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Servidor de la estación: difunde líneas a los rovers conectados y recibe las que ellos envían. */
class LinkServer(private val onLine: (String) -> Unit = {}, private val onClients: (Int) -> Unit) {
    private var server: ServerSocket? = null
    private val clients = CopyOnWriteArrayList<Pair<Socket, OutputStream>>()
    @Volatile private var greeting: String? = null
    val port: Int get() = server?.localPort ?: 0

    fun start(preferredPort: Int): Int {
        val s = runCatching { ServerSocket(preferredPort) }.getOrElse { ServerSocket(0) }
        server = s
        thread(name = "link-accept", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                runCatching {
                    c.tcpNoDelay = true
                    val o = c.getOutputStream()
                    greeting?.let { o.write((it + "\n").toByteArray()); o.flush() }
                    val entry = c to o
                    clients.add(entry)
                    onClients(clients.size)
                    thread(name = "link-read", isDaemon = true) {
                        runCatching {
                            val r = BufferedReader(InputStreamReader(c.getInputStream()))
                            while (true) { val l = r.readLine() ?: break; onLine(l) }
                        }
                        runCatching { c.close() }
                        if (clients.remove(entry)) onClients(clients.size)
                    }
                }
            }
        }
        return s.localPort
    }

    /** Línea que recibe todo cliente nuevo al conectarse (datos de la base). */
    fun setGreeting(line: String) { greeting = line }

    fun broadcast(line: String) {
        val bytes = (line + "\n").toByteArray()
        for (c in clients) {
            val ok = runCatching { c.second.write(bytes); c.second.flush() }.isSuccess
            if (!ok) { runCatching { c.first.close() }; if (clients.remove(c)) onClients(clients.size) }
        }
    }

    fun stop() {
        runCatching { server?.close() }
        for (c in clients) runCatching { c.first.close() }
        clients.clear()
        server = null
    }
}

/** Cliente del rover: se reconecta solo mientras esté activo y puede enviar líneas a la estación. */
class LinkClient(
    private val host: String, private val port: Int,
    private val onState: (Boolean) -> Unit, private val onLine: (String) -> Unit,
) {
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var out: OutputStream? = null

    fun start() {
        running = true
        thread(name = "link-client", isDaemon = true) {
            while (running) {
                try {
                    val s = Socket()
                    socket = s
                    s.connect(InetSocketAddress(host, port), 4000)
                    s.soTimeout = 8000
                    s.tcpNoDelay = true
                    out = s.getOutputStream()
                    onState(true)
                    val r = BufferedReader(InputStreamReader(s.getInputStream()))
                    while (running) { val l = r.readLine() ?: break; onLine(l) }
                } catch (_: Exception) {
                } finally {
                    out = null
                    runCatching { socket?.close() }
                    if (running) onState(false)
                }
                if (running) Thread.sleep(1500)
            }
        }
    }

    @Synchronized fun send(line: String): Boolean {
        val o = out ?: return false
        return runCatching { o.write((line + "\n").toByteArray()); o.flush() }.isSuccess
    }

    fun stop() { running = false; runCatching { socket?.close() } }
}

package cl.campo.rtk

import android.content.Context
import android.content.Intent
import android.location.Location
import android.os.Build
import androidx.core.content.ContextCompat
import cl.campo.rtk.data.*
import cl.campo.rtk.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

enum class Role { NONE, BASE, ROVER }

data class GnssUi(
    val epochs: Long = 0, val sats: Int = 0, val signals: Int = 0, val phase: Int = 0, val l5: Int = 0,
    val lat: Double? = null, val lon: Double? = null, val h: Double? = null, val accuracy: Float? = null,
    val unsupported: Boolean = false,
)

data class RoverLive(val lat: Double, val lon: Double, val status: FixStatus)

data class BaseUi(
    val name: String = "", val samples: Int = 0, val fixed: Boolean = false,
    val lat: Double? = null, val lon: Double? = null, val h: Double? = null,
    val clients: Int = 0, val address: String = "", val port: Int = 0, val rover: RoverLive? = null,
)

data class RoverUi(
    val stations: List<Station> = emptyList(), val target: Station? = null, val connected: Boolean = false,
    val base: BaseInfo? = null, val solution: Solution? = null, val baseSilentSec: Int = 0,
)

data class ProjectUi(val id: Long, val name: String, val createdMs: Long, val points: Int)

data class CaptureUi(val name: String, val done: Int, val total: Int)

data class UiState(
    val role: Role = Role.NONE, val gnss: GnssUi = GnssUi(), val base: BaseUi = BaseUi(), val rover: RoverUi = RoverUi(),
    val points: List<SurveyPoint> = emptyList(), val cotaBase: Double = 0.0, val cotaIsDefault: Boolean = true,
    val ephSats: Int = 0, val capture: CaptureUi? = null, val message: String? = null,
    val projects: List<ProjectUi> = emptyList(), val projectId: Long = 0, val projectName: String = "",
)

/**
 * Capa de aplicación: orquesta los adaptadores (GNSS, enlace, efemérides, almacenamiento) y el motor RTK,
 * y expone un único estado observable. Todo el procesamiento ocurre en un hilo propio.
 */
class RtkController(private val app: Context) {
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private val exec = Executors.newSingleThreadScheduledExecutor()
    private val io = Executors.newCachedThreadPool()
    private val gnss = GnssSource(app, exec)
    private val ephRepo = EphemerisRepository(app)
    private val projectStore = ProjectStore(app)
    private val prefs = app.getSharedPreferences("rtk", Context.MODE_PRIVATE)
    private val advertiser = NsdAdvertiser(app)
    private val browser = NsdBrowser(app) { list -> _state.update { it.copy(rover = it.rover.copy(stations = list)) } }
    private val engine = RtkEngine()

    private var server: LinkServer? = null
    private var client: LinkClient? = null
    private var monitor: LinkServer? = null   // diagnóstico: mediciones crudas del rover
    private var ticker: ScheduledFuture<*>? = null
    private var lastLocation: Location? = null

    // Promedio de la posición de la base
    private val sum = DoubleArray(3); private var count = 0
    private var geoidSum = 0.0; private var geoidCount = 0
    private var baseFixed = false
    private var baseName = ""

    // Rover
    private var baseInfo: BaseInfo? = null
    private var lastBaseRxMs = 0L
    private class Capture(val name: String, val total: Int) { val samples = ArrayList<Solution>() }
    private var capture: Capture? = null

    init {
        gnss.onEpoch = ::onEpoch
        gnss.onLocation = ::onLocation
        gnss.onUnsupported = { _state.update { it.copy(gnss = it.gnss.copy(unsupported = true)) } }
        _state.update { it.copy(base = it.base.copy(name = prefs.getString("name", null) ?: "Base ${Build.MODEL}")) }
        loadCurrentProject()
    }

    // ---- Proyectos ----

    fun newProject(name: String) = exec.execute { projectStore.create(name); loadCurrentProject(); syncToBase() }
    fun selectProject(id: Long) = exec.execute { projectStore.select(id); loadCurrentProject(); syncToBase() }
    fun deleteProject(id: Long) = exec.execute { projectStore.delete(id); loadCurrentProject(); syncToBase() }

    /** Carga en el estado el proyecto vigente: sus puntos, su cota de referencia y la base con que se midió. */
    private fun loadCurrentProject() {
        capture = null
        var pr = projectStore.current()
        val live = if (_state.value.role == Role.ROVER && _state.value.rover.connected) baseInfo else null
        if (live != null) {
            // Proyecto abierto con el enlace activo: hereda la base en uso.
            val lla = Geo.ecefToLla(live.ecef)
            pr = pr.copy(baseLine = Protocol.encodeInfo(live),
                cotaBase = if (pr.cotaIsDefault) Math.round((lla[2] - live.geoidSep) * 100) / 100.0 else pr.cotaBase)
            projectStore.update(pr)
        } else baseInfo = pr.baseLine?.let { Protocol.decodeInfo(it) }
        val pts = projectStore.loadPoints()
        _state.update { it.copy(points = pts, cotaBase = pr.cotaBase, cotaIsDefault = pr.cotaIsDefault, capture = null,
            rover = it.rover.copy(base = baseInfo)) }
        publishProjects()
    }

    private fun publishProjects() {
        val cur = projectStore.current()
        val ui = projectStore.projects.map { ProjectUi(it.id, it.name, it.createdMs, projectStore.pointCount(it.id)) }
        _state.update { it.copy(projects = ui, projectId = cur.id, projectName = cur.name) }
    }

    private fun savePoints(list: List<SurveyPoint>) { projectStore.savePoints(list); publishProjects() }

    /** En la base: se sigue el proyecto que el rover tiene abierto, sin mezclarlo con otros. */
    private fun mirrorProject(id: Long, name: String) {
        val existing = projectStore.projects.firstOrNull { it.id == id }
        if (existing == null) projectStore.create(name, id)
        else { if (existing.name != name) projectStore.update(existing.copy(name = name)); projectStore.select(id) }
        loadCurrentProject()
    }

    // ---- Estación ----

    fun startBase(name: String) = exec.execute {
        if (_state.value.role != Role.NONE) return@execute
        baseName = name.ifBlank { "Base" }
        prefs.edit().putString("name", baseName).apply()
        sum.fill(0.0); count = 0; geoidSum = 0.0; geoidCount = 0; baseFixed = false
        val s = LinkServer(onLine = { l -> exec.execute { onRoverLine(l) } }) { n ->
            _state.update { it.copy(base = it.base.copy(clients = n, rover = if (n == 0) null else it.base.rover)) }
        }
        val port = s.start(Protocol.DEFAULT_PORT)
        server = s
        advertiser.start(baseName, port)
        _state.update { it.copy(role = Role.BASE, gnss = GnssUi(), base = BaseUi(name = baseName, address = localAddress(), port = port)) }
        startCommon()
    }

    fun fixBasePosition() = exec.execute { if (count > 0) { baseFixed = true; publishBase() } }

    fun restartBaseAverage() = exec.execute {
        sum.fill(0.0); count = 0; geoidSum = 0.0; geoidCount = 0; baseFixed = false
        _state.update { it.copy(base = it.base.copy(samples = 0, fixed = false, lat = null, lon = null, h = null)) }
    }

    /** Lo que el rover envía a la base: sus puntos, la cota de referencia y su posición en vivo. */
    private fun onRoverLine(line: String) {
        if (_state.value.role != Role.BASE) return
        when {
            line.startsWith("N|") -> { val f = line.split('|', limit = 3); f.getOrNull(1)?.toLongOrNull()?.let { mirrorProject(it, f.getOrNull(2) ?: "Proyecto") } }
            line == "X" -> setBasePoints(emptyList())
            line.startsWith("P|") -> Protocol.decodePoint(line)?.let { p -> setBasePoints(_state.value.points.filter { it.id != p.id } + p) }
            line.startsWith("C|") -> line.substring(2).toDoubleOrNull()?.let { v ->
                projectStore.update(projectStore.current().copy(cotaBase = v, cotaIsDefault = false))
                _state.update { it.copy(cotaBase = v, cotaIsDefault = false) }
            }
            line.startsWith("L|") -> runCatching {
                val f = line.split('|')
                val live = RoverLive(f[1].toDouble(), f[2].toDouble(), FixStatus.valueOf(f[3]))
                _state.update { it.copy(base = it.base.copy(rover = live)) }
            }
        }
    }

    private fun setBasePoints(list: List<SurveyPoint>) {
        savePoints(list)
        _state.update { it.copy(points = list) }
    }

    private fun syncToBase() {
        val c = client ?: return
        val s = _state.value
        c.send("N|${s.projectId}|${s.projectName.replace('|', ' ')}")
        c.send("X"); c.send("C|${s.cotaBase}")
        for (p in s.points) c.send(Protocol.encodePoint(p))
    }

    private fun currentBaseInfo(): BaseInfo? {
        if (count == 0) return null
        return BaseInfo(baseName, baseFixed, doubleArrayOf(sum[0] / count, sum[1] / count, sum[2] / count),
            if (geoidCount > 0) geoidSum / geoidCount else 0.0, count)
    }

    private fun publishBase() {
        val info = currentBaseInfo() ?: return
        val lla = Geo.ecefToLla(info.ecef)
        server?.setGreeting(Protocol.encodeInfo(info))
        _state.update { it.copy(base = it.base.copy(samples = count, fixed = baseFixed, lat = lla[0], lon = lla[1], h = lla[2])) }
    }

    // ---- Rover ----

    fun startRover() = exec.execute {
        if (_state.value.role != Role.NONE) return@execute
        engine.reset()
        _state.update { it.copy(role = Role.ROVER, gnss = GnssUi(), rover = RoverUi(base = baseInfo)) }
        browser.start()
        monitor = LinkServer {}.also { it.start(Protocol.DEFAULT_PORT + 1) }
        io.execute {
            ephRepo.loadCached(); publishEph()
            if (ephRepo.refresh()) publishEph()
        }
        startCommon()
    }

    fun connect(station: Station) = exec.execute {
        client?.stop()
        engine.reset()
        lastBaseRxMs = 0
        _state.update { it.copy(rover = it.rover.copy(target = station, connected = false, solution = null)) }
        val c = LinkClient(station.host, station.port,
            onState = { up -> _state.update { it.copy(rover = it.rover.copy(connected = up)) }; if (up) exec.execute { syncToBase() } },
            onLine = { line -> exec.execute { onBaseLine(line) } })
        client = c
        c.start()
    }

    fun disconnect() = exec.execute {
        client?.stop(); client = null; capture = null
        _state.update { it.copy(rover = it.rover.copy(target = null, connected = false, solution = null), capture = null) }
    }

    private fun onBaseLine(line: String) {
        lastBaseRxMs = System.currentTimeMillis()
        if (line.startsWith("H|")) {
            val info = Protocol.decodeInfo(line) ?: return
            val prev = baseInfo
            if (prev != null && dist(prev.ecef, info.ecef) > 5.0) engine.reset()
            baseInfo = info
            _state.update { s ->
                val lla = Geo.ecefToLla(info.ecef)
                val cota = if (s.cotaIsDefault) Math.round((lla[2] - info.geoidSep) * 100) / 100.0 else s.cotaBase
                s.copy(rover = s.rover.copy(base = info), cotaBase = cota)
            }
            if (prev == null || prev.samples != info.samples || prev.fixed != info.fixed)
                projectStore.update(projectStore.current().copy(baseLine = line, cotaBase = _state.value.cotaBase))
            if (prev == null || _state.value.cotaIsDefault && prev.samples != info.samples) client?.send("C|${_state.value.cotaBase}")
        } else if (line.startsWith("E|")) {
            Protocol.decodeEpoch(line)?.let { engine.onBaseEpoch(it) }
        }
    }

    // ---- Puntos ----

    fun startCapture(name: String, seconds: Int) = exec.execute {
        if (_state.value.rover.solution == null) return@execute
        capture = Capture(name.ifBlank { nextPointName() }, seconds)
        _state.update { it.copy(capture = CaptureUi(capture!!.name, 0, seconds)) }
    }

    fun cancelCapture() = exec.execute { capture = null; _state.update { it.copy(capture = null) } }

    fun nextPointName(): String = "P${(_state.value.points.size + 1)}"

    fun deletePoint(id: Long) = updatePoints { l -> l.filter { it.id != id } }
    fun clearPoints() = updatePoints { emptyList() }

    private fun updatePoints(f: (List<SurveyPoint>) -> List<SurveyPoint>) = exec.execute {
        val next = f(_state.value.points)
        savePoints(next)
        _state.update { it.copy(points = next) }
        syncToBase()
    }

    fun setCotaBase(v: Double) {
        _state.update { it.copy(cotaBase = v, cotaIsDefault = false) }
        exec.execute {
            projectStore.update(projectStore.current().copy(cotaBase = v, cotaIsDefault = false))
            client?.send("C|$v")
        }
    }

    fun exportKmz(out: OutputStream) {
        val s = _state.value
        val info = if (s.role == Role.BASE) currentBaseInfo() else s.rover.base ?: baseInfo
        KmzWriter.write(out, s.projectName.ifBlank { "Levantamiento RTK Campo" }, info, s.cotaBase, s.points)
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private fun finishCapture(c: Capture) {
        val n = c.samples.size
        val mean = DoubleArray(3); val sig = DoubleArray(3); val sd = DoubleArray(3)
        for (s in c.samples) for (i in 0..2) { mean[i] += s.enu[i] / n; sig[i] += s.sigmaEnu[i] / n }
        for (s in c.samples) for (i in 0..2) sd[i] += (s.enu[i] - mean[i]) * (s.enu[i] - mean[i]) / max(1, n - 1)
        val info = baseInfo ?: return
        val bl = Geo.ecefToLla(info.ecef)
        val d = Geo.enuToEcef(mean, bl[0], bl[1])
        val lla = Geo.ecefToLla(doubleArrayOf(info.ecef[0] + d[0], info.ecef[1] + d[1], info.ecef[2] + d[2]))
        val status = c.samples.minOf { it.status }
        val p = SurveyPoint(System.currentTimeMillis(), c.name, System.currentTimeMillis(), status,
            mean[0], mean[1], mean[2], max(sig[0], sqrt(sd[0])), max(sig[1], sqrt(sd[1])), max(sig[2], sqrt(sd[2])),
            lla[0], lla[1], lla[2], n)
        val next = _state.value.points + p
        savePoints(next)
        _state.update { it.copy(points = next, capture = null, message = "Punto ${p.name} guardado (${status.label})") }
        client?.send(Protocol.encodePoint(p))
    }

    // ---- Común ----

    fun stop() = exec.execute {
        ticker?.cancel(false); ticker = null
        gnss.stop()
        advertiser.stop(); browser.stop()
        server?.stop(); server = null
        client?.stop(); client = null
        monitor?.stop(); monitor = null
        capture = null
        app.stopService(Intent(app, RtkService::class.java))
        _state.update { it.copy(role = Role.NONE, capture = null, rover = it.rover.copy(target = null, connected = false, solution = null, stations = emptyList())) }
    }

    private fun startCommon() {
        gnss.start()
        ContextCompat.startForegroundService(app, Intent(app, RtkService::class.java))
        var minutes = 0
        ticker = exec.scheduleAtFixedRate({
            val s = _state.value
            if (s.role == Role.ROVER) {
                val silent = if (lastBaseRxMs == 0L) 0 else ((System.currentTimeMillis() - lastBaseRxMs) / 1000).toInt()
                if (silent != s.rover.baseSilentSec) _state.update { it.copy(rover = it.rover.copy(baseSilentSec = silent)) }
                if (++minutes % 900 == 0) io.execute { if (ephRepo.refresh()) publishEph() }
            }
        }, 1, 1, TimeUnit.SECONDS)
    }

    private fun publishEph() = _state.update { it.copy(ephSats = ephRepo.store?.satCount ?: 0) }

    private fun onLocation(l: Location) {
        lastLocation = l
        if (_state.value.role == Role.BASE && !baseFixed && l.hasAccuracy() && l.accuracy <= 25f && l.hasAltitude()) {
            val e = Geo.llaToEcef(l.latitude, l.longitude, l.altitude)
            for (i in 0..2) sum[i] += e[i]
            count++
            if (Build.VERSION.SDK_INT >= 34 && l.hasMslAltitude()) { geoidSum += l.altitude - l.mslAltitudeMeters; geoidCount++ }
            if (count >= AUTO_FIX_SAMPLES) baseFixed = true
            publishBase()
        }
        _state.update { it.copy(gnss = it.gnss.copy(lat = l.latitude, lon = l.longitude, h = if (l.hasAltitude()) l.altitude else null,
            accuracy = if (l.hasAccuracy()) l.accuracy else null)) }
    }

    private fun onEpoch(e: Epoch) {
        val role = _state.value.role
        val g = _state.value.gnss
        val gnssUi = g.copy(epochs = g.epochs + 1, sats = e.obs.map { "${it.sys}${it.prn}" }.toSet().size,
            signals = e.obs.size, phase = e.obs.count { it.adrValid }, l5 = e.obs.count { it.band < 1300 })
        if (role == Role.BASE) {
            currentBaseInfo()?.let { server?.broadcast(Protocol.encodeInfo(it)) }
            server?.broadcast(Protocol.encodeEpoch(e))
            _state.update { it.copy(gnss = gnssUi) }
        } else if (role == Role.ROVER) {
            monitor?.broadcast(Protocol.encodeEpoch(e))
            val info = baseInfo
            val connected = _state.value.rover.connected
            val approx = lastLocation?.let { if (it.hasAltitude()) Geo.llaToEcef(it.latitude, it.longitude, it.altitude) else null }
            val sol = if (info != null && connected) runCatching { engine.process(e, info.ecef, ephRepo.store, approx) }.getOrNull() else null
            if (sol != null) client?.send(Protocol.encodeLive(sol.lat, sol.lon, sol.status))
            val c = capture
            var capUi = _state.value.capture
            if (c != null && sol != null) {
                c.samples.add(sol)
                capUi = CaptureUi(c.name, c.samples.size, c.total)
                if (c.samples.size >= c.total) { capture = null; _state.update { it.copy(gnss = gnssUi, rover = it.rover.copy(solution = sol)) }; finishCapture(c); return }
            }
            _state.update { it.copy(gnss = gnssUi, rover = it.rover.copy(solution = sol), capture = capUi) }
        }
    }

    private fun dist(a: DoubleArray, b: DoubleArray) =
        sqrt((a[0] - b[0]) * (a[0] - b[0]) + (a[1] - b[1]) * (a[1] - b[1]) + (a[2] - b[2]) * (a[2] - b[2]))

    private fun localAddress(): String = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan") || it.name.startsWith("ap") || it.name.startsWith("swlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }?.hostAddress ?: ""
    }.getOrDefault("")

    companion object { const val AUTO_FIX_SAMPLES = 180 }
}

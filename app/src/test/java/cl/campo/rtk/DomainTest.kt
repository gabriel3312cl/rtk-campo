package cl.campo.rtk

import cl.campo.rtk.domain.*
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream
import kotlin.math.*

class DomainTest {
    private val eph: EphStore by lazy {
        javaClass.getResourceAsStream("/brdc_sample.rnx.gz")!!.use { EphStore.parseRinex(GZIPInputStream(it).bufferedReader()) }
    }
    private val baseLla = doubleArrayOf(-33.45, -70.66, 550.0)
    private val basePos = Geo.llaToEcef(baseLla[0], baseLla[1], baseLla[2])
    private val bTrueEnu = doubleArrayOf(31.20, -18.75, 2.34)
    private val roverPos = Geo.enuToEcef(bTrueEnu, baseLla[0], baseLla[1]).let { doubleArrayOf(basePos[0] + it[0], basePos[1] + it[1], basePos[2] + it[2]) }
    private val omge = 7.2921151467e-5

    /** Simula las observaciones de un receptor en [pos] al tiempo verdadero [tSow] con sesgo de reloj [dtr]. */
    private fun simulate(pos: DoubleArray, tSow: Double, dtr: Double, amb: HashMap<String, Int>, rnd: Random,
                         sigP: Double, sigL: Double, withAzEl: Boolean,
                         drift: Double = 0.0, sigD: Double = 0.0, flags: Int = 1 or 2 or 8): Epoch {
        val lla = Geo.ecefToLla(pos)
        val obs = ArrayList<SatObs>()
        for (sys in charArrayOf('G', 'E', 'C')) for (prn in 1..50) {
            val e = eph.select(sys, prn, tSow) ?: continue
            var tau = 0.075
            var s = e.compute(tSow - tau); var rho = 0.0
            repeat(4) {
                s = e.compute(tSow - tau + s.clk)
                val dx = pos[0] - s.x; val dy = pos[1] - s.y; val dz = pos[2] - s.z
                rho = sqrt(dx * dx + dy * dy + dz * dz) + omge * (s.x * pos[1] - s.y * pos[0]) / C_LIGHT
                tau = rho / C_LIGHT
            }
            val enu = Geo.ecefToEnu(doubleArrayOf(s.x - pos[0], s.y - pos[1], s.z - pos[2]), lla[0], lla[1])
            val el = Math.toDegrees(atan2(enu[2], hypot(enu[0], enu[1])))
            if (el < 15) continue
            val az = Math.toDegrees(atan2(enu[0], enu[1]))
            val tTx = tSow - tau + s.clk
            for (freq in doubleArrayOf(1575.42e6, 1176.45e6)) {
                if (sys == 'C' && freq > 1.5e9) continue
                val band = (freq / 1e6).toInt()
                val lam = C_LIGHT / freq
                val n = amb.getOrPut("$sys$prn/$band@${pos[0]}") { rnd.nextInt(2000) - 1000 }
                val clean = rho + C_LIGHT * (dtr - s.clk)
                fun rhoAt(t: Double): Double { val q = e.compute(t - tau)
                    return sqrt((pos[0] - q.x).pow(2) + (pos[1] - q.y).pow(2) + (pos[2] - q.z).pow(2)) + omge * (q.x * pos[1] - q.y * pos[0]) / C_LIGHT }
                val rate = (rhoAt(tSow + 0.5) - rhoAt(tSow - 0.5)) + C_LIGHT * drift + rnd.nextGaussian() * sigD
                obs.add(SatObs(sys, prn, band, freq, Math.round(tTx * 1e9), clean + rnd.nextGaussian() * sigP,
                    clean + lam * n + 12345.678 + rnd.nextGaussian() * sigL, flags, 40.0, rate,
                    if (withAzEl) az else Double.NaN, if (withAzEl) el else Double.NaN))
            }
        }
        return Epoch(Math.round((tSow + 1e9) * 1e9), obs)
    }

    @Test fun ephemerisParsesAndGivesPlausibleOrbits() {
        assertTrue("satélites: ${eph.satCount}", eph.satCount > 60)
        val t = 6 * 86400.0 + 15 * 3600.0
        val e = eph.select('G', 22, t)!!
        val s = e.compute(t)
        val r = sqrt(s.x * s.x + s.y * s.y + s.z * s.z)
        assertEquals(26_560_000.0, r, 400_000.0)
        assertTrue(abs(s.clk) < 1e-2)
    }

    @Test fun rtkReachesFixWithCentimetreAccuracy() {
        val rnd = Random(7); val amb = HashMap<String, Int>()
        val engine = RtkEngine()
        var sol: Solution? = null
        val t0 = 6 * 86400.0 + 15 * 3600.0
        var firstFix = -1
        for (k in 0 until 60) {
            val tb = t0 + k
            engine.onBaseEpoch(simulate(basePos, tb, 3.1e-4 + k * 2e-7, amb, rnd, 0.8, 0.003, false))
            val rover = simulate(roverPos, tb + 0.37, -8.8e-4 - k * 5e-7, amb, rnd, 0.8, 0.003, false)
            sol = engine.process(rover, basePos, eph)
            if (sol?.status == FixStatus.FIX && firstFix < 0) firstFix = k
        }
        assertNotNull(sol)
        assertEquals(FixStatus.FIX, sol!!.status)
        assertEquals(GeomMode.EPH, sol.mode)
        for (i in 0..2) assertEquals("eje $i", bTrueEnu[i], sol.enu[i], 0.02)
        assertTrue("primer fijo en época $firstFix", firstFix in 0..40)
    }

    @Test fun floatWithoutEphemerisStaysSubMetre() {
        val rnd = Random(3); val amb = HashMap<String, Int>()
        val engine = RtkEngine()
        var sol: Solution? = null
        val t0 = 6 * 86400.0 + 15 * 3600.0
        for (k in 0 until 60) {
            engine.onBaseEpoch(simulate(basePos, t0 + k, 1e-4, amb, rnd, 0.8, 0.003, true))
            sol = engine.process(simulate(roverPos, t0 + k, -2e-4, amb, rnd, 0.8, 0.003, true), basePos, null)
        }
        assertNotNull(sol)
        assertEquals(GeomMode.AZEL, sol!!.mode)
        assertEquals(FixStatus.FLOAT, sol.status)
        for (i in 0..2) assertEquals("eje $i", bTrueEnu[i], sol.enu[i], 0.5)
    }

    @Test fun cycleSlipFromBaseIsHandled() {
        val rnd = Random(11); val amb = HashMap<String, Int>()
        val engine = RtkEngine()
        var sol: Solution? = null
        val t0 = 6 * 86400.0 + 15 * 3600.0
        for (k in 0 until 70) {
            if (k == 30) amb.keys.filter { it.startsWith("G") && it.endsWith("@${basePos[0]}") }.take(3).forEach { amb[it] = amb[it]!! + 7 }
            var b = simulate(basePos, t0 + k, 1e-4, amb, rnd, 0.8, 0.003, false)
            if (k == 30) b = Epoch(b.tRxNanos, b.obs.map { if (it.sys == 'G') SatObs(it.sys, it.prn, it.band, it.freqHz, it.tTxNanos, it.pr, it.adr, it.flags or SatObs.F_SLIP, it.cn0, it.prr) else it })
            engine.onBaseEpoch(b)
            sol = engine.process(simulate(roverPos, t0 + k + 0.2, -2e-4, amb, rnd, 0.8, 0.003, false), basePos, eph)
        }
        assertEquals(FixStatus.FIX, sol!!.status)
        for (i in 0..2) assertEquals(bTrueEnu[i], sol.enu[i], 0.02)
    }

    /** Solo código (como el Galaxy, sin fase): error 3D medio cuadrático con y sin suavizado Doppler. */
    private fun codeOnlyRms(smooth: Boolean): Double {
        val rnd = Random(21); val amb = HashMap<String, Int>()
        val engine = RtkEngine(dopplerSmoothing = smooth)
        val t0 = 6 * 86400.0 + 15 * 3600.0
        var sum = 0.0; var n = 0
        for (k in 0 until 180) {
            engine.onBaseEpoch(simulate(basePos, t0 + k, 1e-4 + k * 3e-7, amb, rnd, 4.0, 0.0, false, 3e-7, 0.1, 1))
            val sol = engine.process(simulate(roverPos, t0 + k + 0.3, -2e-4 - k * 5e-7, amb, rnd, 4.0, 0.0, false, -5e-7, 0.1, 1), basePos, eph)
            if (k >= 60 && sol != null) {
                assertEquals(FixStatus.DGPS, sol.status)
                sum += (0..2).sumOf { (sol.enu[it] - bTrueEnu[it]).pow(2) }; n++
            }
        }
        return sqrt(sum / n)
    }

    @Test fun dopplerSmoothingCutsCodeNoise() {
        val raw = codeOnlyRms(false); val smooth = codeOnlyRms(true)
        println("DGPS simulado, error 3D RMS: sin suavizado %.2f m, con suavizado %.2f m".format(raw, smooth))
        assertTrue("raw=$raw smooth=$smooth", smooth < raw * 0.5)
        assertTrue("smooth=$smooth", smooth < 1.0)
    }

    @Test fun lambdaFindsIntegerVector() {
        val rnd = Random(1)
        val n = 8
        val truth = DoubleArray(n) { (rnd.nextInt(40) - 20).toDouble() }
        val a = Mat(n, n)
        for (i in 0 until n) for (j in 0 until n) a[i, j] = rnd.nextGaussian()
        val q = a * a.t()
        for (i in 0 until n) for (j in 0 until n) q[i, j] = q[i, j] * 0.0004 + if (i == j) 0.0001 else 0.0
        val fl = DoubleArray(n) { truth[it] + 0.02 * rnd.nextGaussian() }
        val r = Lambda.solve(fl, q)!!
        assertArrayEquals(truth, r.candidates[0], 0.0)
        assertTrue(r.s[1] > r.s[0])
    }

    @Test fun protocolRoundTrip() {
        val e = Epoch(123456789012345L, listOf(SatObs('E', 12, 1176, 1176.45e6, 5_000_000_000L, 2.3e7, -1234.5, 11, 38.5, -420.1, 123.0, 45.5)))
        val d = Protocol.decodeEpoch(Protocol.encodeEpoch(e))!!
        assertEquals(e.tRxNanos, d.tRxNanos)
        assertEquals("E12/1176", d.obs[0].key)
        assertEquals(-1234.5, d.obs[0].adr, 0.0)
        assertTrue(d.obs[0].halfOk && d.obs[0].adrValid && !d.obs[0].slip)
        val i = Protocol.decodeInfo(Protocol.encodeInfo(BaseInfo("Estación 1", true, basePos, 27.5, 60)))!!
        assertEquals("Estación 1", i.name); assertTrue(i.fixed); assertEquals(basePos[2], i.ecef[2], 0.0)
    }

    @Test fun linkDeliversLinesOverTcp() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val server = LinkServer {}
        server.setGreeting("H|hola")
        val port = server.start(0)
        val client = LinkClient("127.0.0.1", port, {}, { got.add(it) })
        client.start()
        assertEquals("H|hola", got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        server.broadcast("E|1|")
        assertEquals("E|1|", got.poll(5, java.util.concurrent.TimeUnit.SECONDS))
        client.stop(); server.stop()
    }

    @Test fun roverSendsPointsBackToBase() {
        val got = java.util.concurrent.LinkedBlockingQueue<String>()
        val up = java.util.concurrent.CountDownLatch(1)
        val server = LinkServer(onLine = { got.add(it) }) {}
        val port = server.start(0)
        val client = LinkClient("127.0.0.1", port, { if (it) up.countDown() }, {})
        client.start()
        assertTrue(up.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val p = SurveyPoint(42, "P|1", 1000, FixStatus.FLOAT, 1.5, -2.5, 0.75, 0.1, 0.2, 0.3, -33.5, -70.6, 600.0, 5)
        assertTrue(client.send(Protocol.encodePoint(p)))
        val d = Protocol.decodePoint(got.poll(5, java.util.concurrent.TimeUnit.SECONDS)!!)!!
        assertEquals(p.copy(name = "P 1"), d)
        client.stop(); server.stop()
    }

    @Test fun kmzContainsPointsSurfaceAndContours() {
        val pts = ArrayList<SurveyPoint>()
        var id = 0L
        for (i in 0..3) for (j in 0..3) {
            val e = i * 10.0; val n = j * 10.0; val u = 0.15 * e + 0.05 * n
            val l = Geo.ecefToLla(Geo.enuToEcef(doubleArrayOf(e, n, u), baseLla[0], baseLla[1]).let { doubleArrayOf(basePos[0] + it[0], basePos[1] + it[1], basePos[2] + it[2]) })
            pts.add(SurveyPoint(id++, "P$id", 0, FixStatus.FLOAT, e, n, u, 0.1, 0.1, 0.2, l[0], l[1], l[2], 5))
        }
        val out = ByteArrayOutputStream()
        KmzWriter.write(out, "Prueba", BaseInfo("B", true, basePos, 0.0, 10), 550.0, pts)
        val zip = ZipInputStream(out.toByteArray().inputStream())
        val entry = zip.nextEntry!!
        assertEquals("doc.kml", entry.name)
        val kml = zip.readBytes().toString(Charsets.UTF_8)
        assertEquals(17, Regex("<Point>").findAll(kml).count())
        assertEquals(18, Regex("<Polygon>").findAll(kml).count())
        assertTrue(kml.contains("Curvas de nivel (cada 1.00 m)"))
        assertTrue(kml.contains("Cota 551.00 m"))
        javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(kml.byteInputStream())
    }
}

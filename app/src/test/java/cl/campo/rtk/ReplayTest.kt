package cl.campo.rtk

import cl.campo.rtk.domain.*
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.sqrt

/** Repite el cálculo sobre mediciones reales grabadas (si existen) con y sin suavizado Doppler. */
class ReplayTest {
    @Test fun replayRecordedStreams() {
        val dir = File(System.getProperty("replayDir") ?: return)
        val baseF = File(dir, "base.txt"); val roverF = File(dir, "rover.txt"); val ephF = File(dir, "brdc.rnx.gz")
        if (!baseF.exists() || !roverF.exists()) return
        val eph = if (ephF.exists()) GZIPInputStream(ephF.inputStream()).bufferedReader().use { EphStore.parseRinex(it) } else null
        val info = baseF.readLines().mapNotNull { if (it.startsWith("H|")) Protocol.decodeInfo(it) else null }.last()
        val baseE = baseF.readLines().mapNotNull { if (it.startsWith("E|")) Protocol.decodeEpoch(it) else null }
        val roverE = roverF.readLines().mapNotNull { if (it.startsWith("E|")) Protocol.decodeEpoch(it) else null }
        val out = StringBuilder("base ${baseE.size} épocas, rover ${roverE.size} épocas\n")
        for (win in listOf(1, 5, 10, 20, 50)) {
            val smooth = win > 1
            val engine = RtkEngine(dopplerSmoothing = smooth, smoothingWindow = win)
            var bi = 0
            val sols = ArrayList<Solution>()
            for (r in roverE) {
                while (bi < baseE.size && baseE[bi].tRxNanos <= r.tRxNanos) engine.onBaseEpoch(baseE[bi++])
                engine.process(r, info.ecef, eph)?.let { sols.add(it) }
            }
            val use = sols.drop(sols.size / 3)
            if (use.isEmpty()) { out.append("suavizado=$smooth: sin soluciones\n"); continue }
            val mean = DoubleArray(3) { i -> use.sumOf { it.enu[i] } / use.size }
            val sd = DoubleArray(3) { i -> sqrt(use.sumOf { (it.enu[i] - mean[i]) * (it.enu[i] - mean[i]) } / use.size) }
            out.append("ventana=$win suavizado=%-5s soluciones=%d estados=%s modo=%s sats=%.1f\n  media E=%.2f N=%.2f U=%.2f | dispersión E=%.2f N=%.2f U=%.2f m | sigma informada U=%.2f\n".format(
                smooth, sols.size, use.groupingBy { it.status }.eachCount(), use.last().mode, use.map { it.nSat }.average(),
                mean[0], mean[1], mean[2], sd[0], sd[1], sd[2], use.map { it.sigmaEnu[2] }.average()))
            // tramos de 30 s: cuánto se mueve la media (lo que afecta a un punto promediado)
            val chunks = use.chunked(30).filter { it.size == 30 }.map { c -> c.sumOf { it.enu[2] } / 30 }
            if (chunks.size >= 2) { val m = chunks.average(); out.append("  cota promediada 30 s: dispersión %.2f m en %d tramos\n".format(sqrt(chunks.sumOf { (it - m) * (it - m) } / chunks.size), chunks.size)) }
        }
        File(dir, "resultado.txt").writeText(out.toString())
    }
}

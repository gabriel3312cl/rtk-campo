package cl.campo.rtk.data

import android.content.Context
import cl.campo.rtk.domain.EphStore
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.zip.GZIPInputStream

/**
 * Efemérides de difusión multi-GNSS del servicio IGS (BKG), actualizadas cada 15 minutos.
 * Se guardan en disco para poder trabajar sin conexión durante algunas horas.
 */
class EphemerisRepository(context: Context) {
    private val cache = File(context.filesDir, "brdc.rnx.gz")
    @Volatile var store: EphStore? = null; private set
    @Volatile var updatedAtMs: Long = 0; private set

    fun loadCached() {
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 6 * 3600_000L) parse()
    }

    /** Descarga y reemplaza la caché. Devuelve true si quedó una efeméride utilizable. */
    fun refresh(): Boolean {
        val today = LocalDate.now(ZoneOffset.UTC)
        for (day in listOf(today, today.minusDays(1))) {
            val url = "https://igs.bkg.bund.de/root_ftp/IGS/BRDC/%04d/%03d/BRDC00WRD_S_%04d%03d0000_01D_MN.rnx.gz"
                .format(day.year, day.dayOfYear, day.year, day.dayOfYear)
            val tmp = File(cache.parentFile, "brdc.tmp")
            val ok = runCatching {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 10000; c.readTimeout = 20000
                try {
                    if (c.responseCode != 200) return@runCatching false
                    c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
                } finally { c.disconnect() }
                tmp.length() > 20_000 && tmp.renameTo(cache)
            }.getOrDefault(false)
            if (ok && parse()) return true
        }
        return false
    }

    private fun parse(): Boolean = runCatching {
        val s = GZIPInputStream(cache.inputStream()).bufferedReader().use { EphStore.parseRinex(it) }
        if (s.satCount < 20) return false
        store = s; updatedAtMs = cache.lastModified()
        true
    }.getOrDefault(false)
}

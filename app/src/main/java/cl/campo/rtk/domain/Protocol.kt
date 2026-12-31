package cl.campo.rtk.domain

/** Protocolo de enlace base→rover: líneas de texto sobre TCP. */
object Protocol {
    const val SERVICE_TYPE = "_rtkcampo._tcp"
    const val DEFAULT_PORT = 47800
    const val VERSION = 1

    fun encodeInfo(i: BaseInfo): String =
        "H|$VERSION|${i.name.replace('|', ' ')}|${if (i.fixed) 1 else 0}|${i.ecef[0]}|${i.ecef[1]}|${i.ecef[2]}|${i.geoidSep}|${i.samples}"

    fun decodeInfo(line: String): BaseInfo? = runCatching {
        val p = line.split('|')
        if (p[0] != "H" || p[1].toInt() != VERSION) return null
        BaseInfo(p[2], p[3] == "1", doubleArrayOf(p[4].toDouble(), p[5].toDouble(), p[6].toDouble()), p[7].toDouble(), p[8].toInt())
    }.getOrNull()

    fun encodeEpoch(e: Epoch): String {
        val sb = StringBuilder(64 + e.obs.size * 80)
        sb.append("E|").append(e.tRxNanos).append('|')
        for ((i, o) in e.obs.withIndex()) {
            if (i > 0) sb.append(';')
            sb.append(o.sys).append(',').append(o.prn).append(',').append(o.band).append(',').append(o.freqHz).append(',')
                .append(o.tTxNanos).append(',').append(o.pr).append(',').append(o.adr).append(',').append(o.flags).append(',')
                .append(o.cn0).append(',').append(o.prr).append(',').append(o.az).append(',').append(o.el)
        }
        return sb.toString()
    }

    // Rover → base: puntos del levantamiento y posición en vivo
    fun encodePoint(p: SurveyPoint): String = listOf("P", p.id, p.name.replace('|', ' '), p.timeMs, p.status.name,
        p.e, p.n, p.u, p.se, p.sn, p.su, p.lat, p.lon, p.h, p.epochs).joinToString("|")

    fun decodePoint(line: String): SurveyPoint? = runCatching {
        val f = line.split('|')
        if (f[0] != "P") return null
        SurveyPoint(f[1].toLong(), f[2], f[3].toLong(), FixStatus.valueOf(f[4]), f[5].toDouble(), f[6].toDouble(), f[7].toDouble(),
            f[8].toDouble(), f[9].toDouble(), f[10].toDouble(), f[11].toDouble(), f[12].toDouble(), f[13].toDouble(), f[14].toInt())
    }.getOrNull()

    fun encodeLive(lat: Double, lon: Double, status: FixStatus): String = "L|$lat|$lon|${status.name}"

    fun decodeEpoch(line: String): Epoch? = runCatching {
        val p = line.split('|')
        if (p[0] != "E") return null
        val obs = if (p[2].isEmpty()) emptyList() else p[2].split(';').map {
            val f = it.split(',')
            SatObs(f[0][0], f[1].toInt(), f[2].toInt(), f[3].toDouble(), f[4].toLong(), f[5].toDouble(),
                f[6].toDouble(), f[7].toInt(), f[8].toDouble(), f[9].toDouble(), f[10].toDouble(), f[11].toDouble())
        }
        Epoch(p[1].toLong(), obs)
    }.getOrNull()
}

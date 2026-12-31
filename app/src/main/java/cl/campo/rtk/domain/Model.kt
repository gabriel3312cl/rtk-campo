package cl.campo.rtk.domain

enum class FixStatus(val label: String) {
    NONE("Sin solución"), SINGLE("Autónomo"), DGPS("DGPS"), FLOAT("Flotante"), FIX("Fijo")
}

enum class GeomMode { EPH, AZEL }

/** Observación de un satélite/señal. [tTxNanos] es el instante de emisión en ns de semana del sistema. */
class SatObs(
    val sys: Char, val prn: Int, val band: Int, val freqHz: Double,
    val tTxNanos: Long, val pr: Double, val adr: Double, val flags: Int,
    val cn0: Double, val prr: Double, val az: Double = Double.NaN, val el: Double = Double.NaN,
) {
    val key: String get() = "$sys$prn/$band"
    val group: String get() = "$sys/$band"
    val prValid: Boolean get() = flags and F_PR != 0
    val adrValid: Boolean get() = flags and F_ADR != 0
    val slip: Boolean get() = flags and F_SLIP != 0
    val halfOk: Boolean get() = flags and F_HALF != 0
    val lambda: Double get() = C_LIGHT / freqHz

    companion object {
        const val F_PR = 1; const val F_ADR = 2; const val F_SLIP = 4; const val F_HALF = 8
    }
}

/** Época de medición. [tRxNanos]: tiempo GPS de recepción en ns desde la época GPS. */
class Epoch(val tRxNanos: Long, val obs: List<SatObs>)

class Solution(
    val status: FixStatus, val enu: DoubleArray, val sigmaEnu: DoubleArray,
    val nSat: Int, val nPhase: Int, val ratio: Double, val ageSec: Double, val mode: GeomMode,
    val lat: Double, val lon: Double, val h: Double,
)

/** Datos de la estación base que viajan por el enlace. */
class BaseInfo(
    val name: String, val fixed: Boolean, val ecef: DoubleArray,
    val geoidSep: Double, val samples: Int,
)

data class SurveyPoint(
    val id: Long, val name: String, val timeMs: Long, val status: FixStatus,
    val e: Double, val n: Double, val u: Double,
    val se: Double, val sn: Double, val su: Double,
    val lat: Double, val lon: Double, val h: Double, val epochs: Int,
)

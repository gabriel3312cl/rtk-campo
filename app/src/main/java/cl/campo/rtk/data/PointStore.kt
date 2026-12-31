package cl.campo.rtk.data

import android.content.Context
import cl.campo.rtk.domain.FixStatus
import cl.campo.rtk.domain.SurveyPoint
import java.io.File

/** Un proyecto agrupa los puntos de un levantamiento, con su cota de referencia y la base usada. */
data class Project(
    val id: Long, val name: String, val createdMs: Long,
    val cotaBase: Double = 0.0, val cotaIsDefault: Boolean = true, val baseLine: String? = null,
)

/** Persistencia de proyectos: un índice y un archivo de puntos por proyecto (una línea por punto). */
class ProjectStore(context: Context) {
    private val dir = File(context.filesDir, "proyectos").apply { mkdirs() }
    private val index = File(dir, "indice.tsv")
    private val prefs = context.getSharedPreferences("rtk", Context.MODE_PRIVATE)
    private val list = ArrayList<Project>()
    val projects: List<Project> get() = list
    var currentId: Long = 0; private set

    init {
        runCatching {
            if (index.exists()) index.readLines().forEach { l ->
                val f = l.split('\t')
                if (f.size >= 5) list.add(Project(f[0].toLong(), f[1], f[2].toLong(), f[3].toDouble(), f[4] == "1", f.getOrNull(5)?.ifEmpty { null }))
            }
        }
        if (list.isEmpty()) {
            // Primera vez (o versión anterior sin proyectos): se conserva lo ya medido como "Proyecto 1".
            val p = Project(System.currentTimeMillis(), "Proyecto 1", System.currentTimeMillis(),
                prefs.getFloat("cotaBase", 0f).toDouble(), !prefs.contains("cotaBase"), prefs.getString("base", null))
            list.add(p)
            val old = File(context.filesDir, "puntos.tsv")
            if (old.exists()) old.renameTo(pointsFile(p.id))
            saveIndex()
        }
        currentId = prefs.getLong("proyecto", 0L).takeIf { id -> list.any { it.id == id } } ?: list.last().id
    }

    fun current(): Project = list.first { it.id == currentId }

    fun create(name: String, id: Long = System.currentTimeMillis()): Project {
        val p = Project(id, name.replace('\t', ' ').ifBlank { "Proyecto ${list.size + 1}" }, System.currentTimeMillis())
        list.add(p); saveIndex(); select(id)
        return p
    }

    fun select(id: Long) {
        if (list.none { it.id == id }) return
        currentId = id
        prefs.edit().putLong("proyecto", id).apply()
    }

    fun update(p: Project) {
        val i = list.indexOfFirst { it.id == p.id }
        if (i >= 0) { list[i] = p; saveIndex() }
    }

    fun delete(id: Long) {
        list.removeAll { it.id == id }
        pointsFile(id).delete()
        if (list.isEmpty()) list.add(Project(System.currentTimeMillis(), "Proyecto 1", System.currentTimeMillis()))
        saveIndex()
        if (currentId == id) select(list.last().id)
    }

    fun pointCount(id: Long): Int = runCatching { pointsFile(id).readLines().count { it.isNotBlank() } }.getOrDefault(0)

    fun loadPoints(id: Long = currentId): List<SurveyPoint> = runCatching {
        pointsFile(id).readLines().mapNotNull { l ->
            val f = l.split('\t')
            if (f.size < 14) null else SurveyPoint(f[0].toLong(), f[1], f[2].toLong(), FixStatus.valueOf(f[3]),
                f[4].toDouble(), f[5].toDouble(), f[6].toDouble(), f[7].toDouble(), f[8].toDouble(), f[9].toDouble(),
                f[10].toDouble(), f[11].toDouble(), f[12].toDouble(), f[13].toInt())
        }
    }.getOrDefault(emptyList())

    fun savePoints(points: List<SurveyPoint>, id: Long = currentId) {
        runCatching {
            pointsFile(id).writeText(points.joinToString("\n") { p ->
                listOf(p.id, p.name.replace('\t', ' '), p.timeMs, p.status.name, p.e, p.n, p.u, p.se, p.sn, p.su,
                    p.lat, p.lon, p.h, p.epochs).joinToString("\t")
            })
        }
    }

    private fun pointsFile(id: Long) = File(dir, "puntos-$id.tsv")

    private fun saveIndex() {
        runCatching {
            index.writeText(list.joinToString("\n") { p ->
                listOf(p.id, p.name, p.createdMs, p.cotaBase, if (p.cotaIsDefault) 1 else 0, p.baseLine ?: "").joinToString("\t")
            })
        }
    }
}

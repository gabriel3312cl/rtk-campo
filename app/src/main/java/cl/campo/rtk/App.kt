package cl.campo.rtk

import android.app.Application
import org.osmdroid.config.Configuration
import java.io.File

class App : Application() {
    val controller: RtkController by lazy { RtkController(this) }

    override fun onCreate() {
        super.onCreate()
        // OpenStreetMap exige identificar la app; las teselas se guardan en caché para verlas sin conexión.
        Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = File(filesDir, "osmdroid")
            osmdroidTileCache = File(cacheDir, "teselas")
        }
    }
}

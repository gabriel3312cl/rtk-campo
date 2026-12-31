package cl.campo.rtk

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cl.campo.rtk.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val controller = (application as App).controller
        setContent { RtkTheme { AppRoot(controller) } }
        // Arranque automatizado para pruebas: am start ... --es role base|rover [--es host IP]
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (savedInstanceState == null && granted) when (intent?.getStringExtra("role")) {
            "base" -> controller.startBase(controller.state.value.base.name)
            "rover" -> {
                controller.startRover()
                intent.getStringExtra("host")?.let { controller.connect(cl.campo.rtk.data.Station(it, it, cl.campo.rtk.domain.Protocol.DEFAULT_PORT)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(controller: RtkController) {
    val state by controller.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var capture by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    val view = LocalView.current
    DisposableEffect(state.role) {
        view.keepScreenOn = state.role == Role.ROVER
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(state.message) {
        state.message?.let { controller.consumeMessage(); snackbar.showSnackbar(it) }
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) pending?.invoke()
        else scope.launch { snackbar.showSnackbar("Se necesita la ubicación precisa para leer los satélites.") }
        pending = null
    }
    val withPermission: (() -> Unit) -> Unit = { action ->
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) action()
        else {
            pending = action
            val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
            permLauncher.launch(perms.toTypedArray())
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.google-earth.kmz")) { uri ->
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.openOutputStream(uri)!!.use { controller.exportKmz(it) } }.isSuccess
            }
            snackbar.showSnackbar(if (ok) "KMZ guardado. Ábrelo con Google Earth." else "No se pudo guardar el archivo.")
        }
    }

    val titles = listOf("Enlace", "Medir", "Mapa", "Puntos")
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(if (tab == 0) "RTK Campo" else titles[tab]) }, actions = {
                if (tab == 3 && state.points.isNotEmpty()) {
                    IconButton(onClick = { exportLauncher.launch("${state.projectName.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().ifEmpty { "levantamiento" }}-${LocalDate.now()}.kmz") }) {
                        Icon(Icons.Filled.FileDownload, contentDescription = "Exportar a KMZ")
                    }
                    if (state.role != Role.BASE) IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.DeleteSweep, contentDescription = "Borrar todos los puntos") }
                }
            })
        },
        bottomBar = {
            NavigationBar {
                val icons = listOf(Icons.Filled.CellTower, Icons.Filled.GpsFixed, Icons.Filled.Map, Icons.Filled.Place)
                titles.forEachIndexed { i, t ->
                    NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = {
                        if (i == 3 && state.points.isNotEmpty()) BadgedBox(badge = { Badge { Text("${state.points.size}") } }) { Icon(icons[i], contentDescription = null) }
                        else Icon(icons[i], contentDescription = null)
                    }, label = { Text(t) })
                }
            }
        },
        floatingActionButton = {
            if ((tab == 1 || tab == 2) && state.role == Role.ROVER && state.rover.solution != null && state.capture == null)
                ExtendedFloatingActionButton(onClick = { capture = true }, icon = { Icon(Icons.Filled.AddLocationAlt, contentDescription = null) }, text = { Text("Marcar punto") })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Box(Modifier.fillMaxSize().padding(pad)) {
            when (tab) {
                0 -> LinkScreen(state, controller, withPermission)
                1 -> MeasureScreen(state, controller)
                2 -> MapScreen(state)
                else -> PointsScreen(state, controller)
            }
        }
    }

    if (capture) CaptureDialog(controller.nextPointName(), onDismiss = { capture = false }) { name, secs ->
        controller.startCapture(name, secs); capture = false
    }
    if (confirmClear) AlertDialog(
        onDismissRequest = { confirmClear = false },
        title = { Text("¿Borrar los ${state.points.size} puntos?") },
        text = { Text("Se eliminan del teléfono. Los KMZ ya exportados no cambian.") },
        confirmButton = { TextButton(onClick = { controller.clearPoints(); confirmClear = false }) { Text("Borrar") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } })
}

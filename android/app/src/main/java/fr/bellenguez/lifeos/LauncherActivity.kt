package fr.bellenguez.lifeos

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.Offset
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * LifeOS Launcher — l'écran d'accueil est le cockpit :
 * heure, bloc en cours, blocs du jour cochables, agenda, apps, dossiers.
 * Balayage vers la gauche : notifications.
 */
class LauncherActivity : ComponentActivity() {

    companion object {
        /** Incrémenté à chaque appui home : l'UI referme sections et overlays. */
        val homeSignal = androidx.compose.runtime.mutableIntStateOf(0)
        /** Incrémenté quand une app est installée / désinstallée / mise à jour. */
        val packagesVersion = androidx.compose.runtime.mutableIntStateOf(0)
        private const val HOST_ID = 1024
        private const val REQ_BIND = 71
        private const val REQ_CONFIG = 72
    }

    lateinit var widgetHost: android.appwidget.AppWidgetHost
    lateinit var awm: android.appwidget.AppWidgetManager
    val widgetsVersion = androidx.compose.runtime.mutableIntStateOf(0)
    private var pendingWidgetId = -1

    /** La liste des apps suit le système : installée = visible, désinstallée = oubliée partout. */
    private val pkgReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            val pkg = i?.data?.schemeSpecificPart
            val replacing = i?.getBooleanExtra(Intent.EXTRA_REPLACING, false) ?: false
            if (i?.action == Intent.ACTION_PACKAGE_REMOVED && pkg != null && !replacing) {
                Store.forgetApp(pkg)
            }
            if (i?.action == Intent.ACTION_PACKAGE_ADDED && pkg != null && !replacing) {
                if (pkg != packageName) {
                    Flash.show("Installation interdite : $pkg")
                    c?.let { uninstallApp(it, pkg) }
                }
            }
            packagesVersion.intValue++
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        Store.auditStreak()              // jour raté (NN non cochés) → streak remis à zéro
        NoteStore.purgeExpired(this)     // corbeille : au-delà de 30 jours, c'est fini
        NoteStore.sweepOrphanMedia(this) // médias des notes détruites depuis le web
        widgetHost = android.appwidget.AppWidgetHost(this, HOST_ID)
        awm = android.appwidget.AppWidgetManager.getInstance(this)
        registerReceiver(
            pkgReceiver,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            }
        )
        Store.migrateCalendarKey()       // `cal_sync` (synchronisée à tort) → `wl_calendars`
        // Les pièces jointes d'avant la v4.1 n'ont pas de clé distante : on les téléverse
        // en tâche de fond, une fois, sans rien demander. Silencieux si hors ligne.
        Thread { runCatching { MediaSync.pushPending(this) } }.start()
        // migration : l'app Anki épinglée est remplacée par un vrai widget
        if (Store.rawString("anki_widget_migration") == null) {
            Store.removePinnedApp("com.ichi2.anki")
            Store.putRaw("anki_widget_migration", "1")
        }
        // migration : ancien emplacement Anki unique → grille de widgets
        Store.rawString("anki_widget_id")?.toIntOrNull()?.takeIf { it > 0 }?.let { old ->
            if (Store.widgets().isEmpty()) {
                Store.saveWidgets(
                    listOf(JSONObject().put("id", old).put("c", 0).put("r", 0).put("w", 4).put("h", 2))
                )
            }
            Store.putRaw("anki_widget_id", "-1")
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { homeSignal.intValue++ }
        })
        Notifs.schedule(this)            // rappels des blocs restants d'aujourd'hui
        handleFocusIntent(intent)        // notif « Entrer en focus » à l'ouverture
        // Le clavier ne doit JAMAIS masquer ce qu'on est en train d'écrire : on prend la
        // main sur les insets (la fenêtre ne se redimensionne plus toute seule) et chaque
        // écran qui contient un champ remonte son contenu avec `imePadding()`.
        // Contrepartie : le contenu passe sous les barres système → chaque racine ajoute
        // `windowInsetsPadding(WindowInsets.systemBars)` pour retrouver la mise en page.
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent { LauncherScreen() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // une action de notif ne doit pas être écrasée par le retour-accueil
        if (!handleFocusIntent(intent)) homeSignal.intValue++
    }

    /** Notif « Entrer en focus » : verrouille sur le bloc si le planning et les perms le permettent. */
    private fun handleFocusIntent(intent: Intent): Boolean {
        val id = intent.getLongExtra(Notifs.EXTRA_FOCUS_ID, -1L)
        if (id <= 0L) return false
        intent.removeExtra(Notifs.EXTRA_FOCUS_ID) // à usage unique
        if (Schedule.today().none { it.id == id }) return false
        if (!hasUsageAccess(this) || !canOverlay(this)) return false
        Store.startFocus(id)
        startForegroundService(Intent(this, FocusService::class.java))
        startActivity(Intent(this, BlockerActivity::class.java))
        return true
    }

    override fun onDestroy() {
        try { unregisterReceiver(pkgReceiver) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        if (Store.isDayClosed()) startActivity(Intent(this, SleepActivity::class.java))
        else if (Store.focusActive()) startActivity(Intent(this, BlockerActivity::class.java))
    }

    /**
     * Oublie les widgets dont le fournisseur n'existe plus (app désinstallée, id périmé).
     * Ils ne se dessinaient jamais mais gardaient leur place dans la grille et faisaient
     * répéter à AppWidgetService « cannot find widget for appWidgetId=… » toutes les 10 s.
     * Appelé après `startListening()` : avant, l'hôte n'est pas prêt et un widget valide
     * pourrait être pris pour un mort.
     */
    private fun purgeDeadWidgets() {
        val all = Store.widgets()
        val dead = all.filter { awm.getAppWidgetInfo(it.optInt("id")) == null }
        if (dead.isEmpty()) return
        dead.forEach { runCatching { widgetHost.deleteAppWidgetId(it.optInt("id")) } }
        Store.saveWidgets(all - dead.toSet())
        widgetsVersion.intValue++
    }

    override fun onStart() {
        super.onStart()
        try { widgetHost.startListening() } catch (_: Exception) {}
        runCatching { purgeDeadWidgets() }
    }

    override fun onStop() {
        try { widgetHost.stopListening() } catch (_: Exception) {}
        super.onStop()
    }

    /* ----- Widgets : liaison / placement sur la grille 4×3 ----- */

    fun addWidget(info: android.appwidget.AppWidgetProviderInfo) {
        val id = widgetHost.allocateAppWidgetId()
        pendingWidgetId = id
        if (awm.bindAppWidgetIdIfAllowed(id, info.provider)) {
            configureOrCommit(id)
        } else {
            @Suppress("DEPRECATION")
            startActivityForResult(
                Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider),
                REQ_BIND
            )
        }
    }

    private fun configureOrCommit(id: Int) {
        val info = awm.getAppWidgetInfo(id)
        if (info?.configure != null) {
            try {
                widgetHost.startAppWidgetConfigureActivityForResult(this, id, 0, REQ_CONFIG, null)
            } catch (e: Exception) { commitWidget(id) }
        } else commitWidget(id)
    }

    private fun overlaps(a: JSONObject, c: Int, r: Int, w: Int, h: Int): Boolean {
        val ac = a.optInt("c", 0); val ar = a.optInt("r", 0)
        val aw = a.optInt("w", 1); val ah = a.optInt("h", 1)
        return ac < c + w && c < ac + aw && ar < r + h && r < ar + ah
    }

    fun findFreeSlot(list: List<JSONObject>, w: Int, h: Int): Pair<Int, Int> {
        val maxR = (list.maxOfOrNull { it.optInt("r", 0) + it.optInt("h", 1) } ?: 0)
        for (r in 0..(maxR + 2)) {
            for (c in 0..(4 - w)) {
                if (list.none { overlaps(it, c, r, w, h) }) return c to r
            }
        }
        return 0 to maxR
    }

    private fun commitWidget(id: Int) {
        val info = awm.getAppWidgetInfo(id)
        val d = resources.displayMetrics.density
        val wCells = ((((info?.minWidth ?: 0) / d) / 90f) + 0.999f).toInt().coerceIn(1, 4)
        val hCells = ((((info?.minHeight ?: 0) / d) / 92f) + 0.999f).toInt().coerceIn(1, 4)
        val list = Store.grid().toMutableList()
        val (c, r) = findFreeSlot(list, wCells, hCells)
        list.add(
            JSONObject()
                .put("type", "widget")
                .put("id", id)
                .put("c", c)
                .put("r", r)
                .put("w", wCells)
                .put("h", hCells)
        )
        Store.saveGrid(list)
        widgetsVersion.intValue++
        pendingWidgetId = -1
        Flash.show("Widget ajouté")
    }

    fun removeGridItem(key: String) {
        val list = Store.grid().toMutableList()
        val item = list.find { blockKey(it) == key } ?: return
        if (item.optString("type") == "widget") {
            try { widgetHost.deleteAppWidgetId(item.optInt("id")) } catch (_: Exception) {}
        }
        list.remove(item)
        Store.saveGrid(list)
        widgetsVersion.intValue++
        Flash.show("Élément retiré")
    }

    fun removeWidget(id: Int) {
        removeGridItem("widget_$id")
    }

    fun adjustGridItemPosition(key: String, newC: Int, newR: Int) {
        val list = Store.grid().toMutableList()
        val item = list.find { blockKey(it) == key } ?: return
        val w = item.optInt("w", 1)
        val c = newC.coerceIn(0, 4 - w)
        val r = newR.coerceAtLeast(0)
        item.put("c", c).put("r", r)
        Store.saveGrid(list)
        widgetsVersion.intValue++
    }

    fun adjustGridItemSize(key: String, newW: Int, newH: Int) {
        val list = Store.grid().toMutableList()
        val item = list.find { blockKey(it) == key } ?: return
        val c = item.optInt("c", 0)
        val w = newW.coerceIn(1, 4 - c)
        val h = newH.coerceIn(1, 8)
        item.put("w", w).put("h", h)
        Store.saveGrid(list)
        widgetsVersion.intValue++
    }

    /** Déplace/redimensionne sur la grille, libre. */
    fun adjustGridItem(key: String, dc: Int, dr: Int, dw: Int, dh: Int) {
        val list = Store.grid().toMutableList()
        val item = list.find { blockKey(it) == key } ?: return
        val oldW = item.optInt("w", 1)
        val oldH = item.optInt("h", 1)
        val w = (oldW + dw).coerceIn(1, 4)
        val h = (oldH + dh).coerceIn(1, 8)
        val c = (item.optInt("c", 0) + dc).coerceIn(0, 4 - w)
        val r = (item.optInt("r", 0) + dr).coerceAtLeast(0)
        item.put("c", c).put("r", r).put("w", w).put("h", h)
        Store.saveGrid(list)
        widgetsVersion.intValue++
    }

    fun adjustWidget(id: Int, dc: Int, dr: Int, dw: Int, dh: Int) {
        adjustGridItem("widget_$id", dc, dr, dw, dh)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val id = data?.getIntExtra(
            android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, pendingWidgetId
        ) ?: pendingWidgetId
        when (requestCode) {
            REQ_BIND ->
                if (resultCode == RESULT_OK) configureOrCommit(id)
                else if (id != -1) widgetHost.deleteAppWidgetId(id)
            REQ_CONFIG ->
                if (resultCode == RESULT_OK) commitWidget(id)
                else if (id != -1) widgetHost.deleteAppWidgetId(id)
        }
    }
}
/* ----- Notifications : ouverture du volet + sourdine ----- */

@SuppressLint("WrongConstant", "PrivateApi")
private fun expandNotifications(ctx: Context) {
    try {
        val service = ctx.getSystemService("statusbar")
        Class.forName("android.app.StatusBarManager")
            .getMethod("expandNotificationsPanel")
            .invoke(service)
    } catch (_: Exception) {}
}

private fun isSilenced(ctx: Context): Boolean {
    val nm = ctx.getSystemService(NotificationManager::class.java)
    return nm.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
}

private fun toggleSilence(ctx: Context) {
    val nm = ctx.getSystemService(NotificationManager::class.java)
    if (!nm.isNotificationPolicyAccessGranted) {
        ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
        return
    }
    nm.setInterruptionFilter(
        if (isSilenced(ctx)) NotificationManager.INTERRUPTION_FILTER_ALL
        else NotificationManager.INTERRUPTION_FILTER_PRIORITY
    )
}

/* ----- Fonctions Android standard sur une app (ce qu'un launcher normal propose) ----- */

private fun newTask(i: Intent) = i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Désinstallation : c'est le système qui demande confirmation. */
private fun uninstallApp(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(newTask(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg"))))
    } catch (e: Exception) {
        appInfo(ctx, pkg)
    }
}

/** Infos de l'app : permissions, stockage, notifications, désactivation d'une app système. */
private fun appInfo(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(
            newTask(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$pkg")
                )
            )
        )
    } catch (_: Exception) {}
}

private fun openStore(ctx: Context, pkg: String) {
    Flash.show("Téléchargement d'applications strictement interdit")
}

/** Une app système ne se désinstalle pas : on renvoie vers Infos (désactiver / désinstaller la MAJ). */
private fun isSystemApp(ctx: Context, pkg: String): Boolean = try {
    val f = ctx.packageManager.getApplicationInfo(pkg, 0).flags
    (f and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
        (f and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
} catch (e: Exception) { false }

/** Raccourcis de l'app (appui long façon Android) — réservé au launcher par défaut. */
private fun shortcutsOf(ctx: Context, pkg: String): List<android.content.pm.ShortcutInfo> = try {
    val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
    val q = android.content.pm.LauncherApps.ShortcutQuery()
        .setPackage(pkg)
        .setQueryFlags(
            android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
        )
    la.getShortcuts(q, android.os.Process.myUserHandle()).orEmpty()
} catch (e: Exception) { emptyList() }

private fun startShortcut(ctx: Context, s: android.content.pm.ShortcutInfo) {
    try {
        val la = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE) as android.content.pm.LauncherApps
        la.startShortcut(s.`package`, s.id, null, null, android.os.Process.myUserHandle())
    } catch (_: Exception) {}
}

private fun shortcutLabel(s: android.content.pm.ShortcutInfo): String =
    (s.longLabel ?: s.shortLabel ?: s.id).toString()

fun blockKey(item: JSONObject): String = when (item.optString("type")) {
    "widget" -> "widget_${item.optInt("id")}"
    "app" -> "app_${item.optString("pkg")}"
    "folder" -> "folder_${item.optString("name")}"
    else -> "block_${item.hashCode()}"
}

/* Layout épinglé : [{"type":"app","pkg":"..."} | {"type":"folder","name":"...","apps":["pkg",...]}] */
private fun layout(): JSONArray = try { JSONArray(Store.launcherLayout()) } catch (e: Exception) { JSONArray() }
private fun saveLayout(arr: JSONArray) = Store.saveLauncherLayout(arr.toString())

private val FR_DAYS = listOf("L", "M", "M", "J", "V", "S", "D")

/** Cache process de la liste des apps : l'accueil s'affiche sans attendre le PackageManager. */
private var appsCache: List<Pair<String, String>> = emptyList()

private fun queryApps(pm: android.content.pm.PackageManager): List<Pair<String, String>> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return pm.queryIntentActivities(intent, 0)
        .filter { !InstallGuard.isForbidden(it.activityInfo.packageName) }
        .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
        .distinctBy { it.first }
        .sortedBy { it.second.lowercase() }
}

private fun keyOf(cal: Calendar): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

private fun frDate(key: String): String = try {
    val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
    SimpleDateFormat("EEE d MMM", Locale.FRANCE).format(d).uppercase()
} catch (e: Exception) { key }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LauncherScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val pm = ctx.packageManager

    // Liste des apps chargée HORS du fil principal (interroger le PackageManager et
    // charger tous les labels prenait des centaines de ms : c'était le gel visible au
    // retour du menu des apps ouvertes). Le cache process rend l'affichage instantané.
    val pkgVersion = LauncherActivity.packagesVersion.intValue
    var allApps by remember { mutableStateOf(appsCache) }
    LaunchedEffect(pkgVersion) {
        val fresh = withContext(Dispatchers.IO) { queryApps(pm) }
        appsCache = fresh
        allApps = fresh
    }
    val labelOf = remember(allApps) { allApps.toMap() }

    var logged by remember { mutableStateOf(!Supa.configured() || Store.session() != null) }
    if (!logged) {
        AuthScreen(onLogged = { logged = true })
        return
    }

    // visite guidée : une seule fois par appareil, superposée au vrai launcher
    // (elle met en évidence les vrais éléments — le launcher doit donc être rendu dessous)
    var onboarded by remember { mutableStateOf(Store.onboarded()) }
    var goPlanAfterOnb by remember { mutableStateOf(false) }
    val tourState = remember { TourState() }

    // rappels de bloc : demander la permission de notification une fois (Android 13+)
    val notifPerm = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { Notifs.schedule(ctx) }
    LaunchedEffect(Unit) {
        if (Notifs.enabled() && android.os.Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    var tick by remember { mutableIntStateOf(0) }
    var showAll by remember { mutableStateOf(false) }
    var showAnkiPicker by remember { mutableStateOf(false) }
    var showClockPicker by remember { mutableStateOf(false) }
    var blockMenu by remember { mutableStateOf<Int?>(null) } // appui long sur un bloc du jour
    var editWidget by remember { mutableStateOf<Int?>(null) } // ✎ sur un widget
    var isEditMode by remember { mutableStateOf(false) }     // mode organisation de la grille
    var selectedKey by remember { mutableStateOf<String?>(null) } // bloc sélectionné
    var isInteracting by remember { mutableStateOf(false) }   // glisser ou redimensionner en cours
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragStartC by remember { mutableIntStateOf(0) }
    var dragStartR by remember { mutableIntStateOf(0) }
    var resizingKey by remember { mutableStateOf<String?>(null) }
    var resizeOffset by remember { mutableStateOf(Offset.Zero) }
    var resizeStartW by remember { mutableIntStateOf(1) }
    var resizeStartH by remember { mutableIntStateOf(1) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var showPerms by remember { mutableStateOf(false) }
    // saveable : la section (notes en tête) doit survivre si Android tue le launcher
    // pendant qu'une autre app (caméra…) est au premier plan
    var section by rememberSaveable { mutableStateOf<String?>(null) } // plan / week / notes / why / streak
    // onboarding « planifier mon premier bloc » → ouvre PLAN une fois l'écran monté
    LaunchedEffect(goPlanAfterOnb) {
        if (goPlanAfterOnb) { section = "plan"; goPlanAfterOnb = false }
    }
    var search by remember { mutableStateOf("") }
    var openFolder by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var shortcutsFor by remember { mutableStateOf<String?>(null) } // raccourcis d'une app
    var widgetPkg by remember { mutableStateOf<String?>(null) }    // widgets d'une app seulement
    var askDelete by remember { mutableStateOf(false) }             // suppression de compte
    var deleteWord by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var widgetAppPick by remember { mutableStateOf<String?>(null) } // app choisie dans le sélecteur
    var widgetSearch by remember { mutableStateOf("") }             // recherche d'app du sélecteur
    var pickFolderFor by remember { mutableStateOf<String?>(null) }
    var newFolderName by remember { mutableStateOf("") }
    var layoutVersion by remember { mutableIntStateOf(0) }
    var dataVersion by remember { mutableIntStateOf(0) }

    // geste home (ou retour) → tout refermer, accueil nu.
    // Le premier passage est ignoré : à la recréation de l'activité (retour caméra…),
    // l'effet se relance et refermait la section restaurée.
    var homeSigSeen by remember { mutableStateOf(false) }
    val homeSig = LauncherActivity.homeSignal.intValue
    LaunchedEffect(homeSig) {
        if (!homeSigSeen) { homeSigSeen = true; return@LaunchedEffect }
        section = null; showAll = false; showAnkiPicker = false; showClockPicker = false
        menuFor = null; pickFolderFor = null; showPerms = false; blockMenu = null; editWidget = null
        shortcutsFor = null; widgetPkg = null; widgetAppPick = null; widgetSearch = ""
        isEditMode = false; selectedKey = null; openFolder = null; showNewFolderDialog = false
        isInteracting = false; draggingKey = null; resizingKey = null
    }

    // le launcher tourne sans fin : le passage à minuit doit déclencher l'audit du streak
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000); tick++
            if (Store.auditStreak()) dataVersion++
        }
    }
    DisposableEffect(Unit) {
        Supa.startRealtime {
            dataVersion++
            Notifs.schedule(ctx)
        }
        onDispose { Supa.stopRealtime() }
    }
    // sync : rapatrie les changements faits sur l'ordi (< 5 s)
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            val changed = withContext(Dispatchers.IO) { Supa.pollAndPull() }
            if (changed) { dataVersion++; Notifs.schedule(ctx) } // planning changé sur l'ordi
        }
    }

    // le planning a changé (édition locale ou sync) → replanifier les rappels
    fun pushAsync() { Thread { Supa.tryPush() }.start(); Notifs.schedule(ctx) }

    fun launch(pkg: String) {
        if (InstallGuard.isForbidden(pkg)) {
            Flash.show("Téléchargement d'applications strictement interdit")
            return
        }
        pm.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it) }
    }

    val act = ctx as LauncherActivity

    fun pinApp(pkg: String) {
        val list = Store.grid().toMutableList()
        if (list.any { it.optString("type") == "app" && it.optString("pkg") == pkg }) {
            Flash.show("Déjà à l'accueil")
            return
        }
        val defaultW = 2
        val defaultH = 1
        val (c, r) = act.findFreeSlot(list, defaultW, defaultH)
        list.add(
            JSONObject()
                .put("type", "app")
                .put("pkg", pkg)
                .put("c", c)
                .put("r", r)
                .put("w", defaultW)
                .put("h", defaultH)
        )
        Store.saveGrid(list)
        layoutVersion++
        Flash.show("Épinglé à l'accueil")
    }

    fun unpin(pkg: String) {
        Store.removePinnedApp(pkg)
        layoutVersion++
        Flash.show("Retiré de l'accueil")
    }

    fun addToFolder(pkg: String, folderName: String) {
        val list = Store.grid().toMutableList()
        var folder = list.find { it.optString("type") == "folder" && it.optString("name") == folderName }
        if (folder == null) {
            val (c, r) = act.findFreeSlot(list, 2, 1)
            folder = JSONObject()
                .put("type", "folder")
                .put("name", folderName)
                .put("apps", JSONArray())
                .put("c", c)
                .put("r", r)
                .put("w", 2)
                .put("h", 1)
            list.add(folder)
        }
        val apps = folder!!.getJSONArray("apps")
        for (j in 0 until apps.length()) {
            if (apps.getString(j) == pkg) {
                Flash.show("Déjà dans $folderName")
                return
            }
        }
        apps.put(pkg)
        Store.saveGrid(list)
        layoutVersion++
        Flash.show("Ajouté à $folderName")
    }

    fun removeFolder(name: String) {
        val list = Store.grid().toMutableList()
        list.removeAll { it.optString("type") == "folder" && it.optString("name") == name }
        Store.saveGrid(list)
        layoutVersion++
        Flash.show("Dossier supprimé")
        if (openFolder == name) openFolder = null
    }

    val folderNames = remember(layoutVersion, pkgVersion, act.widgetsVersion.intValue) {
        Store.grid()
            .filter { it.optString("type") == "folder" }
            .map { it.optString("name") }
    }

    // homeSig : retour de focus/certification → relecture immédiate des coches
    val blocks = remember(tick, dataVersion, homeSig) { Schedule.today() }
    val checks = remember(tick, dataVersion, homeSig) { Store.checks() }
    val target = remember(tick, dataVersion, homeSig) { Schedule.focusTarget(blocks, checks) }

    fun startFocusOn(idx: Int) {
        val block = blocks.getOrNull(idx) ?: return
        if (!hasUsageAccess(ctx) || !canOverlay(ctx)) {
            showPerms = true
        } else {
            Store.startFocus(block.id)
            ctx.startForegroundService(Intent(ctx, FocusService::class.java))
            ctx.startActivity(Intent(ctx, BlockerActivity::class.java))
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Bw.Black)
            .pointerInput(Unit) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onHorizontalDrag = { _, amount -> drag += amount },
                    onDragEnd = { if (drag > 140f) expandNotifications(ctx) }
                )
            }
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = 28.dp)
    ) {

        /* ----- Tête : heure + streak + sourdine ----- */
        Spacer(Modifier.height(56.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            val now = remember(tick) { Date() }
            Column {
                Text(
                    SimpleDateFormat("HH:mm", Locale.FRANCE).format(now),
                    color = Bw.White, fontSize = 52.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    modifier = Modifier.combinedClickable(
                        onClick = {
                            val pkg = Store.rawString("clock_shortcut")
                            if (pkg == null) showClockPicker = true else launch(pkg)
                        },
                        onLongClick = { showClockPicker = true }
                    )
                )
                Text(
                    SimpleDateFormat("EEEE d MMMM", Locale.FRANCE).format(now).uppercase(),
                    color = Bw.G4, fontSize = 11.sp, letterSpacing = 3.sp, fontWeight = FontWeight.Bold
                )
            }
            val streak = remember(tick, dataVersion, homeSig) { Store.streak }
            Text(
                "STREAK : $streak",
                color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                modifier = Modifier
                    .tourAnchor(tourState, "streak")
                    .border(1.dp, Bw.G4)
                    .clickable { section = "streak" }
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )
        }
        Spacer(Modifier.height(14.dp))
        val hasNn = remember(blocks) { blocks.any { it.nn } }
        val nnOk = remember(blocks, checks) { hasNn && blocks.filter { it.nn }.all { it.id in checks } }
        val isDayClosed = remember(tick, dataVersion, homeSig) { Store.isDayClosed() }
        val cutoff = remember(tick, dataVersion, homeSig) { Store.sleepCutoff() }

        Text(
            when {
                isDayClosed -> "JOURNÉE FERMÉE · SOMMEIL"
                blocks.isEmpty() -> "RIEN DE PLANIFIÉ — PLANIFIER"
                target != null -> "› ${blocks[target].name.uppercase()}"
                else -> "JOURNÉE TERMINÉE"
            },
            color = if (target != null) Bw.White else Bw.G4,
            fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
            modifier = Modifier.tourAnchor(tourState, "now").clickable {
                if (isDayClosed) ctx.startActivity(Intent(ctx, SleepActivity::class.java))
                else section = "plan"
            }
        )
        if (isDayClosed) {
            Spacer(Modifier.height(10.dp))
            Text(
                "OUVRIR L'ÉCRAN SOMMEIL",
                color = Bw.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, Bw.G4)
                    .clickable { ctx.startActivity(Intent(ctx, SleepActivity::class.java)) }
                    .padding(vertical = 12.dp)
            )
        } else if (nnOk) {
            Spacer(Modifier.height(10.dp))
            Text(
                "CLOSE THE DAY",
                color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Bw.White)
                    .clickable {
                        val onTime = Store.closeDay()
                        InstallGuard.disableTetheringAndNetwork(ctx)
                        SleepManager.scheduleUnlock(ctx)
                        if (onTime) {
                            Flash.show("Journée fermée à l'heure ! Streak +1")
                        } else {
                            Flash.show("Fermée après $cutoff : Streak remis à zéro")
                        }
                        dataVersion++
                        pushAsync()
                        ctx.startActivity(Intent(ctx, SleepActivity::class.java))
                    }
                    .padding(vertical = 12.dp)
            )
        } else if (target != null) {
            Spacer(Modifier.height(10.dp))
            Text(
                "ENTRER EN FOCUS",
                color = Bw.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .tourAnchor(tourState, "focus_btn")
                    .border(1.dp, Bw.White)
                    .clickable { startFocusOn(target) }
                    .padding(vertical = 12.dp)
            )
        }
        Spacer(Modifier.height(20.dp))

        /* À venir : uniquement l'inhabituel — événements NON récurrents, strictement futurs,
           3 max, ordre chronologique. (Aujourd'hui = déjà des blocs cochables du plan.) */
        val upcoming = remember(dataVersion, tick) {
            Store.events()
                .filter { it.optString("rec", "none") == "none" && it.optString("d") > Store.dateKey(0) }
                .sortedWith(compareBy({ it.optString("d") }, { it.optString("t") }))
                .take(3)
        }

        /* ----- Blocs du jour + agenda + apps ----- */
        LazyColumn(Modifier.weight(1f), userScrollEnabled = !isInteracting) {
            if (blocks.isNotEmpty()) {
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            .tourAnchor(tourState, "today"),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Label("Aujourd'hui")
                        val doneCount = blocks.count { it.id in checks }
                        Label("$doneCount / ${blocks.size}", color = Bw.G5)
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Bw.G2)) {
                        Box(
                            Modifier
                                .fillMaxWidth(
                                    (blocks.count { it.id in checks }.toFloat() / blocks.size).coerceIn(0f, 1f)
                                )
                                .height(2.dp)
                                .background(Bw.White)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
                itemsIndexed(blocks) { i, b ->
                    val done = b.id in checks
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (!Store.focusActive()) {
                                        Store.setCheck(b.id, !done)
                                        dataVersion++
                                        pushAsync()
                                    }
                                },
                                onLongClick = { blockMenu = i }
                            )
                            .padding(vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            Modifier
                                .size(16.dp)
                                .then(
                                    if (done) Modifier.background(Bw.White)
                                    else Modifier.border(1.dp, Bw.G4)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (done) Text("✕", color = Bw.Black, fontSize = 9.sp, fontWeight = FontWeight.Black)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(b.time, color = Bw.G4, fontSize = 10.sp, modifier = Modifier.width(72.dp))
                        Text(
                            b.name.uppercase(),
                            color = if (done) Bw.G4 else Bw.White,
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            textDecoration = if (done) TextDecoration.LineThrough else null,
                            modifier = Modifier.weight(1f)
                        )
                        if (b.nn) {
                            Text(
                                "NN", color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 3.dp)
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(18.dp)) }
            }

            if (upcoming.isNotEmpty()) {
                item {
                    Label("À venir", modifier = Modifier.padding(bottom = 4.dp))
                }
                items(upcoming) { e ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { section = "plan" }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            frDate(e.optString("d")),
                            color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp, modifier = Modifier.width(86.dp)
                        )
                        Text(
                            e.optString("t"),
                            color = Bw.G4, fontSize = 10.sp, modifier = Modifier.width(48.dp)
                        )
                        Text(
                            e.optString("n").uppercase(),
                            color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        if (e.optBoolean("nn")) {
                            Text(
                                "NN", color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 3.dp)
                            )
                        }
                    }
                }
                item { Spacer(Modifier.height(18.dp)) }
            }

            /* ----- Accueil : grille unifiée modulaire (apps, dossiers, widgets) ----- */
            item {
                val gridVer = layoutVersion + act.widgetsVersion.intValue
                val liveItems = remember(gridVer, pkgVersion) {
                    Store.grid().filter { item ->
                        when (item.optString("type")) {
                            "widget" -> act.awm.getAppWidgetInfo(item.optInt("id")) != null
                            else -> true
                        }
                    }
                }

                Row(
                    Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label(if (isEditMode) "Accueil — Édition" else "Accueil")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!isEditMode) {
                            Text(
                                "✎ ORGANISER",
                                color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                                modifier = Modifier
                                    .border(1.dp, Bw.G4)
                                    .clickable { isEditMode = true }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        } else {
                            Text(
                                "+ APP",
                                color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                modifier = Modifier
                                    .border(1.dp, Bw.G3)
                                    .clickable { showAll = true; search = "" }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Text(
                                "+ WIDGET",
                                color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                modifier = Modifier
                                    .border(1.dp, Bw.G3)
                                    .clickable { showAnkiPicker = true }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Text(
                                "+ DOSSIER",
                                color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                modifier = Modifier
                                    .border(1.dp, Bw.G3)
                                    .clickable { showNewFolderDialog = true }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                            )
                            Text(
                                "OK",
                                color = Bw.Black, fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                                modifier = Modifier
                                    .background(Bw.White)
                                    .clickable { isEditMode = false; selectedKey = null }
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (liveItems.isEmpty()) {
                    Text(
                        "Aucun élément à l'accueil. Touche ✎ ORGANISER ou appuie longuement sur une app dans APPS pour l'épingler.",
                        color = Bw.G4, fontSize = 12.sp, lineHeight = 19.sp
                    )
                } else {
                    val maxRow = (liveItems.maxOfOrNull { it.optInt("r", 0) + it.optInt("h", 1) } ?: 0)
                    val displayedRows = (maxRow + (if (isEditMode) 2 else 0)).coerceAtLeast(if (isEditMode) 3 else 1)
                    val cellH = 88.dp

                    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cellW = maxWidth / 4
                        val density = LocalDensity.current
                        val cellW_px = with(density) { cellW.toPx() }
                        val cellH_px = with(density) { cellH.toPx() }

                        Box(Modifier.fillMaxWidth().height(cellH * displayedRows)) {
                            // En mode édition : repères subtils de la grille
                            if (isEditMode) {
                                for (r in 0 until displayedRows) {
                                    for (c in 0 until 4) {
                                        Box(
                                            Modifier
                                                .offset(x = cellW * c, y = cellH * r)
                                                .size(cellW, cellH)
                                                .padding(2.dp)
                                                .border(0.5.dp, Bw.G2)
                                        )
                                    }
                                }
                            }

                            // Cadre d'accroche (snap preview) lors du déplacement
                            val curDraggingKey = draggingKey
                            val curResizingKey = resizingKey
                            if (curDraggingKey != null) {
                                val draggedItem = liveItems.find { blockKey(it) == curDraggingKey }
                                if (draggedItem != null) {
                                    val deltaC = (dragOffset.x / cellW_px).roundToInt()
                                    val deltaR = (dragOffset.y / cellH_px).roundToInt()
                                    val snapC = (dragStartC + deltaC).coerceIn(0, 4 - draggedItem.optInt("w", 1))
                                    val snapR = (dragStartR + deltaR).coerceAtLeast(0)
                                    Box(
                                        Modifier
                                            .offset(x = cellW * snapC, y = cellH * snapR)
                                            .size(cellW * draggedItem.optInt("w", 1), cellH * draggedItem.optInt("h", 1))
                                            .padding(3.dp)
                                            .border(1.dp, Bw.White)
                                            .background(androidx.compose.ui.graphics.Color(0x33FFFFFF))
                                    )
                                }
                            } else if (curResizingKey != null) {
                                val resizedItem = liveItems.find { blockKey(it) == curResizingKey }
                                if (resizedItem != null) {
                                    val deltaW = (resizeOffset.x / cellW_px).roundToInt()
                                    val deltaH = (resizeOffset.y / cellH_px).roundToInt()
                                    val snapW = (resizeStartW + deltaW).coerceIn(1, 4 - resizedItem.optInt("c", 0))
                                    val snapH = (resizeStartH + deltaH).coerceIn(1, 8)
                                    Box(
                                        Modifier
                                            .offset(
                                                x = cellW * resizedItem.optInt("c", 0),
                                                y = cellH * resizedItem.optInt("r", 0)
                                            )
                                            .size(cellW * snapW, cellH * snapH)
                                            .padding(3.dp)
                                            .border(1.dp, Bw.White)
                                            .background(androidx.compose.ui.graphics.Color(0x33FFFFFF))
                                    )
                                }
                            }

                            liveItems.forEach { item ->
                                val key = blockKey(item)
                                val isThisDragging = (key == draggingKey)
                                val isThisResizing = (key == resizingKey)
                                val isThisSelected = (key == selectedKey)

                                val itemC = item.optInt("c", 0)
                                val itemR = item.optInt("r", 0)
                                val itemW = item.optInt("w", 1)
                                val itemH = item.optInt("h", 1)

                                val currentOffsetX = if (isThisDragging) {
                                    cellW * dragStartC + with(density) { dragOffset.x.toDp() }
                                } else {
                                    cellW * itemC
                                }
                                val currentOffsetY = if (isThisDragging) {
                                    cellH * dragStartR + with(density) { dragOffset.y.toDp() }
                                } else {
                                    cellH * itemR
                                }

                                val currentW = if (isThisResizing) {
                                    val deltaW = (resizeOffset.x / cellW_px).roundToInt()
                                    cellW * (resizeStartW + deltaW).coerceIn(1, 4 - itemC)
                                } else {
                                    cellW * itemW
                                }
                                val currentH = if (isThisResizing) {
                                    val deltaH = (resizeOffset.y / cellH_px).roundToInt()
                                    cellH * (resizeStartH + deltaH).coerceIn(1, 8)
                                } else {
                                    cellH * itemH
                                }

                                androidx.compose.runtime.key(key) {
                                    Box(
                                        Modifier
                                            .offset(x = currentOffsetX, y = currentOffsetY)
                                            .size(width = currentW, height = currentH)
                                            .padding(3.dp)
                                            .background(Bw.Black)
                                            .border(
                                                1.dp,
                                                when {
                                                    isThisSelected -> Bw.White
                                                    isEditMode -> Bw.G4
                                                    else -> Bw.G3
                                                }
                                            )
                                    ) {
                                        BlockContent(
                                            item = item,
                                            isEditMode = isEditMode,
                                            onLaunch = { pkg -> launch(pkg) },
                                            onOpenFolder = { name -> openFolder = name },
                                            onLongClick = {
                                                if (!isEditMode) {
                                                    if (item.optString("type") == "app") {
                                                        menuFor = item.optString("pkg")
                                                    } else if (item.optString("type") == "folder") {
                                                        openFolder = item.optString("name")
                                                    } else {
                                                        isEditMode = true
                                                        selectedKey = key
                                                    }
                                                }
                                            },
                                            widgetHost = act.widgetHost,
                                            awm = act.awm,
                                            labelOf = labelOf
                                        )

                                        if (isEditMode) {
                                            // Surface de glisser-déposer sur tout le bloc
                                            Box(
                                                Modifier
                                                    .fillMaxSize()
                                                    .clickable { selectedKey = key }
                                                    .pointerInput(key) {
                                                        detectDragGestures(
                                                            onDragStart = {
                                                                selectedKey = key
                                                                draggingKey = key
                                                                dragOffset = Offset.Zero
                                                                dragStartC = itemC
                                                                dragStartR = itemR
                                                                isInteracting = true
                                                            },
                                                            onDrag = { change, amount ->
                                                                change.consume()
                                                                dragOffset += amount
                                                            },
                                                            onDragEnd = {
                                                                val deltaC = (dragOffset.x / cellW_px).roundToInt()
                                                                val deltaR = (dragOffset.y / cellH_px).roundToInt()
                                                                val targetC = (dragStartC + deltaC).coerceIn(0, 4 - itemW)
                                                                val targetR = (dragStartR + deltaR).coerceAtLeast(0)
                                                                act.adjustGridItemPosition(key, targetC, targetR)
                                                                draggingKey = null
                                                                dragOffset = Offset.Zero
                                                                isInteracting = false
                                                            },
                                                            onDragCancel = {
                                                                draggingKey = null
                                                                dragOffset = Offset.Zero
                                                                isInteracting = false
                                                            }
                                                        )
                                                    }
                                            )

                                            // Bouton de suppression (coin supérieur droit)
                                            Box(
                                                Modifier
                                                    .align(Alignment.TopEnd)
                                                    .clickable { act.removeGridItem(key) }
                                                    .padding(6.dp)
                                            ) {
                                                Text("✕", color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                            }

                                            // Poignée de redimensionnement (coin inférieur droit)
                                            Box(
                                                Modifier
                                                    .size(36.dp)
                                                    .align(Alignment.BottomEnd)
                                                    .pointerInput(key) {
                                                        detectDragGestures(
                                                            onDragStart = {
                                                                selectedKey = key
                                                                resizingKey = key
                                                                resizeOffset = Offset.Zero
                                                                resizeStartW = itemW
                                                                resizeStartH = itemH
                                                                isInteracting = true
                                                            },
                                                            onDrag = { change, amount ->
                                                                change.consume()
                                                                resizeOffset += amount
                                                            },
                                                            onDragEnd = {
                                                                val deltaW = (resizeOffset.x / cellW_px).roundToInt()
                                                                val deltaH = (resizeOffset.y / cellH_px).roundToInt()
                                                                val targetW = (resizeStartW + deltaW).coerceIn(1, 4 - itemC)
                                                                val targetH = (resizeStartH + deltaH).coerceIn(1, 8)
                                                                act.adjustGridItemSize(key, targetW, targetH)
                                                                resizingKey = null
                                                                resizeOffset = Offset.Zero
                                                                isInteracting = false
                                                            },
                                                            onDragCancel = {
                                                                resizingKey = null
                                                                resizeOffset = Offset.Zero
                                                                isInteracting = false
                                                            }
                                                        )
                                                    }
                                            ) {
                                                Text(
                                                    "⌟",
                                                    color = if (isThisSelected) Bw.White else Bw.G4,
                                                    fontSize = 18.sp,
                                                    fontWeight = FontWeight.Black,
                                                    modifier = Modifier
                                                        .align(Alignment.BottomEnd)
                                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // Barre d'ajustement précise (flèches et L± H±) pour le bloc sélectionné
                    if (isEditMode && selectedKey != null && liveItems.any { blockKey(it) == selectedKey }) {
                        Spacer(Modifier.height(8.dp))
                        val selectedItem = liveItems.first { blockKey(it) == selectedKey }
                        val selLabel = when (selectedItem.optString("type")) {
                            "app" -> (labelOf[selectedItem.optString("pkg")] ?: selectedItem.optString("pkg")).lowercase()
                            "folder" -> selectedItem.optString("name").lowercase()
                            "widget" -> "widget"
                            else -> "bloc"
                        }
                        Text(
                            "SÉLECTION : $selLabel (${selectedItem.optInt("w", 1)}×${selectedItem.optInt("h", 1)})",
                            color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                "←" to intArrayOf(-1, 0, 0, 0), "→" to intArrayOf(1, 0, 0, 0),
                                "↑" to intArrayOf(0, -1, 0, 0), "↓" to intArrayOf(0, 1, 0, 0),
                                "L−" to intArrayOf(0, 0, -1, 0), "L+" to intArrayOf(0, 0, 1, 0),
                                "H−" to intArrayOf(0, 0, 0, -1), "H+" to intArrayOf(0, 0, 0, 1)
                            ).forEach { (s, d) ->
                                Text(
                                    s, color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .border(1.dp, Bw.G3)
                                        .clickable { act.adjustGridItem(selectedKey!!, d[0], d[1], d[2], d[3]) }
                                        .padding(vertical = 10.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "RETIRER", color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                letterSpacing = 2.sp, textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .border(1.dp, Bw.G3)
                                    .clickable { act.removeGridItem(selectedKey!!); selectedKey = null }
                                    .padding(vertical = 10.dp)
                            )
                            Text(
                                "OK", color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black,
                                letterSpacing = 2.sp, textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .background(Bw.White)
                                    .clickable { selectedKey = null }
                                    .padding(vertical = 10.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        /* ----- Pied : toutes les sections, directement depuis l'accueil.
           Barre volontairement GROSSE : cases bordées, texte blanc, larges zones
           tactiles — c'est la navigation principale, elle doit se voir. ----- */
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                Triple("PLAN", "nav_plan", { section = "plan" }),
                Triple("NOTES", "nav_notes", { section = "notes" }),
                Triple("PQ?", "nav_why", { section = "why" }),
                Triple("APPS", "nav_apps", { showAll = true; search = "" }),
                Triple("STREAK", "nav_streak", { section = "streak" }),
            ).forEach { (label, anchorId, act) ->
                Text(
                    label,
                    color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .tourAnchor(tourState, anchorId)
                        .border(1.dp, Bw.G3)
                        .clickable { act() }
                        .padding(vertical = 20.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    /* ----- Sections plein écran (ex-app, désormais dans le launcher) ----- */
    section?.let { s ->
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
        ) {
            Spacer(Modifier.height(34.dp))
            Box(Modifier.weight(1f)) {
                val onChange: () -> Unit = { dataVersion++; pushAsync() }
                when (s) {
                    "plan" -> PlanCalScreen(onChange = onChange)
                    "notes" -> NotesScreen(onChange = onChange)
                    "why" -> WhyScreen(dataVersion, onChange = onChange)
                    "streak" -> StreakScreen(dataVersion, onChange = onChange)
                }
            }
            // La visite guidée reste rejouable : on ne comprend pas tout du premier coup,
            // et sans ça elle serait invérifiable une fois l'app installée.
            // Suppression de compte : obligatoire pour publier sur Google Play dès qu'une
            // app permet de créer un compte. Doit exister dans l'app ET sur le web.
            if (s == "streak" && Store.session() != null) {
                Text(
                    "SUPPRIMER MON COMPTE",
                    color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { askDelete = true }
                        .padding(vertical = 12.dp)
                )
            }
            if (s == "streak") {
                Text(
                    "REVOIR LA VISITE GUIDÉE",
                    color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            Store.clearOnboarded()
                            onboarded = false
                            section = null
                        }
                        .padding(vertical = 12.dp)
                )
            }
            Text(
                "FERMER",
                color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { section = null }
                    .padding(vertical = 14.dp)
            )
        }
    }

    if (showPerms) {
        PermissionsSheet(onDone = { showPerms = false })
    }

    /* ----- Menu bloc du jour (appui long) ----- */
    blockMenu?.let { i ->
        val b = blocks.getOrNull(i)
        if (b == null) { blockMenu = null } else {
            val done = b.id in checks
            // reporter un bloc NN coûte le streak : confirmation obligatoire
            var confirmPostpone by remember(i) { mutableStateOf(false) }
            fun postpone() {
                Store.postponeEventToTomorrow(b.id)
                Flash.show("Reporté à demain")
                blockMenu = null
                dataVersion++; pushAsync()
            }
            Column(
                Modifier.fillMaxSize().background(Bw.Black)
                    .windowInsetsPadding(WindowInsets.systemBars).padding(28.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Label(b.time)
                Text(
                    b.name.uppercase(),
                    color = Bw.White, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp
                )
                Spacer(Modifier.height(24.dp))
                if (confirmPostpone) {
                    Text(
                        "Bloc NON NÉGOCIABLE.\nLe reporter à demain remet ton streak à ZÉRO (${Store.streak} → 0).",
                        color = Bw.White, fontSize = 15.sp, lineHeight = 24.sp
                    )
                    Spacer(Modifier.height(20.dp))
                    BwButton("Reporter quand même — streak à 0") {
                        Store.streak = 0
                        postpone()
                    }
                    Spacer(Modifier.height(10.dp))
                    BwButton("Annuler", ghost = true) { confirmPostpone = false }
                } else {
                    if (!done) {
                        BwButton("Entrer en focus dessus") { blockMenu = null; startFocusOn(i) }
                        Spacer(Modifier.height(10.dp))
                    }
                    BwButton(if (done) "Décocher" else "Cocher", ghost = true) {
                        if (!Store.focusActive()) {
                            Store.setCheck(b.id, !done)
                            dataVersion++; pushAsync()
                        }
                        blockMenu = null
                    }
                    // récurrent : l'occurrence du jour est trouée (exd) et une copie
                    // unique est créée demain — la série ne bouge pas
                    if (!done && b.id != 0L) {
                        Spacer(Modifier.height(10.dp))
                        BwButton(
                            if (b.nn) "Reporter à demain (NN…)" else "Reporter à demain",
                            ghost = true
                        ) {
                            if (b.nn) confirmPostpone = true else postpone()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    BwButton("Éditer dans le plan", ghost = true) { blockMenu = null; section = "plan" }
                    Spacer(Modifier.height(10.dp))
                    BwButton("Annuler", ghost = true) { blockMenu = null }
                }
            }
        }
    }

    /* ----- Overlay : raccourci de l'horloge ----- */
    if (showClockPicker) {
        Column(Modifier.fillMaxSize().background(Bw.Black).windowInsetsPadding(WindowInsets.systemBars).padding(24.dp)) {
            Spacer(Modifier.height(30.dp))
            Label("Raccourci de l'horloge — quelle app ouvrir ?", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(allApps) { (pkg, label) ->
                    Text(
                        label.lowercase(),
                        color = Bw.G5, fontSize = 17.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                Store.putRaw("clock_shortcut", pkg)
                                Flash.show("Horloge → ${label.lowercase()}")
                                showClockPicker = false
                            }
                            .padding(vertical = 9.dp)
                    )
                }
            }
            BwButton("Fermer", ghost = true) { showClockPicker = false }
            Spacer(Modifier.height(14.dp))
        }
    }

    /* ----- Overlay : choix d'un widget, en DEUX temps -----
       Une liste à plat de tous les widgets du téléphone est illisible : on ne sait pas à
       quelle app appartient « Analyse des cartes ». On cherche donc une app, on la touche,
       puis on choisit parmi SES widgets. Entrer par le menu d'une app saute la 1re étape. */
    if (showAnkiPicker) {
        val act = ctx as LauncherActivity
        // widgetPkg vient du menu d'une app → on ouvre directement sur ses widgets
        val chosen = widgetPkg ?: widgetAppPick
        val byApp = remember(pkgVersion) {
            act.awm.installedProviders
                .groupBy { it.provider.packageName }
                .toList()
                .sortedBy { (pkg, _) -> (labelOf[pkg] ?: pkg).lowercase() }
        }
        val providers = remember(chosen, pkgVersion) {
            act.awm.installedProviders
                .filter { it.provider.packageName == chosen }
                .sortedBy { it.loadLabel(pm).lowercase() }
        }

        fun closePicker() {
            showAnkiPicker = false; widgetPkg = null; widgetAppPick = null; widgetSearch = ""
        }

        Column(
            Modifier.fillMaxSize().background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars).imePadding().padding(24.dp)
        ) {
            Spacer(Modifier.height(30.dp))

            if (chosen == null) {
                /* ----- Étape 1 : quelle app ? ----- */
                Label("Widgets — choisir une app", color = Bw.White)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = widgetSearch, onValueChange = { widgetSearch = it },
                    label = { Text("CHERCHER UNE APP", fontSize = 10.sp, letterSpacing = 2.sp) },
                    modifier = Modifier.fillMaxWidth(), colors = bwFieldColors(),
                    textStyle = TextStyle(fontSize = 15.sp)
                )
                Spacer(Modifier.height(6.dp))
                val shown = byApp.filter { (pkg, _) ->
                    widgetSearch.isBlank() ||
                        (labelOf[pkg] ?: pkg).contains(widgetSearch, ignoreCase = true)
                }
                if (shown.isEmpty()) {
                    Text("Aucune app ne correspond.", color = Bw.G4, fontSize = 13.sp)
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown) { (pkg, list) ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { widgetAppPick = pkg }
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                (labelOf[pkg] ?: pkg).lowercase(),
                                color = Bw.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${list.size}",
                                color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.border(1.dp, Bw.G3)
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            } else {
                /* ----- Étape 2 : lequel de ses widgets ? ----- */
                Label("Widgets — ${(labelOf[chosen] ?: chosen).lowercase()}", color = Bw.White)
                Spacer(Modifier.height(10.dp))
                if (providers.isEmpty()) {
                    Text("Cette app ne fournit aucun widget.", color = Bw.G4, fontSize = 13.sp)
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(providers) { info ->
                        val d = ctx.resources.displayMetrics.density
                        val wc = (((info.minWidth / d) / 90f) + 0.999f).toInt().coerceIn(1, 4)
                        val hc = (((info.minHeight / d) / 92f) + 0.999f).toInt().coerceIn(1, 3)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable { act.addWidget(info); closePicker() }
                                .padding(vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                info.loadLabel(pm).lowercase(),
                                color = Bw.White, fontSize = 16.sp,
                                modifier = Modifier.weight(1f)
                            )
                            // taille annoncée : on sait ce qu'on pose avant de le poser
                            Text(
                                "$wc×$hc",
                                color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
                // retour à la liste des apps — sauf si on est entré par le menu d'une app
                if (widgetPkg == null) {
                    BwButton("← Choisir une autre app", ghost = true) { widgetAppPick = null }
                    Spacer(Modifier.height(8.dp))
                }
            }

            BwButton("Fermer") { closePicker() }
            Spacer(Modifier.height(14.dp))
        }
    }

    /* ----- Overlay : toutes les apps ----- */
    if (showAll) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(20.dp)
        ) {
            OutlinedTextField(
                value = search, onValueChange = { search = it },
                label = { Text("CHERCHER", fontSize = 10.sp, letterSpacing = 2.sp) },
                modifier = Modifier.fillMaxWidth(), colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(6.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(allApps.filter { search.isBlank() || it.second.contains(search, ignoreCase = true) }) { (pkg, label) ->
                    Text(
                        label.lowercase(),
                        color = Bw.White, fontSize = 19.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = { launch(pkg); showAll = false },
                                onLongClick = { menuFor = pkg }
                            )
                            .padding(vertical = 9.dp)
                    )
                }
            }
            Text(
                "FERMER",
                color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showAll = false }
                    .padding(vertical = 14.dp)
            )
        }
    }

    /* ----- Menu app (appui long) : LifeOS + tout ce qu'Android sait faire sur une app ----- */
    menuFor?.let { pkg ->
        val shortcuts = remember(pkg) { shortcutsOf(ctx, pkg) }
        val system = remember(pkg) { isSystemApp(ctx, pkg) }
        // On arrive ici par un appui long depuis la liste des apps, où le clavier de
        // recherche est souvent encore ouvert : il masquerait les actions. On le referme.
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(pkg) { focus.clearFocus(force = true) }
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .verticalScroll(androidx.compose.foundation.rememberScrollState())
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Spacer(Modifier.height(40.dp))
            Text(
                (labelOf[pkg] ?: pkg).uppercase(),
                color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp
            )
            Text(pkg, color = Bw.G4, fontSize = 11.sp)
            Spacer(Modifier.height(20.dp))

            Label("LifeOS")
            Spacer(Modifier.height(8.dp))
            val inWhitelist = pkg in Store.whitelist()
            BwButton(
                if (inWhitelist) "Autorisée en focus — retirer" else "Autoriser pendant le focus",
                ghost = true
            ) {
                Store.toggleWhitelist(pkg)
                Flash.show(
                    if (inWhitelist) "Bloquée pendant le focus" else "Autorisée pendant le focus"
                )
                menuFor = null
            }
            Spacer(Modifier.height(10.dp))
            val isPinned = Store.grid().any { it.optString("type") == "app" && it.optString("pkg") == pkg }
            if (!isPinned) {
                BwButton("Épingler à l'accueil", ghost = true) { pinApp(pkg); menuFor = null }
            } else {
                BwButton("Organiser sur l'accueil", ghost = true) {
                    isEditMode = true
                    selectedKey = "app_$pkg"
                    menuFor = null
                }
                Spacer(Modifier.height(10.dp))
                BwButton("Retirer de l'accueil", ghost = true) { unpin(pkg); menuFor = null }
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Mettre dans un dossier", ghost = true) { pickFolderFor = pkg; menuFor = null }

            Spacer(Modifier.height(22.dp))
            Label("Android")
            Spacer(Modifier.height(8.dp))
            if (shortcuts.isNotEmpty()) {
                BwButton("Raccourcis de l'app · ${shortcuts.size}", ghost = true) {
                    shortcutsFor = pkg; menuFor = null
                }
                Spacer(Modifier.height(10.dp))
            }
            BwButton("Widgets de cette app", ghost = true) {
                widgetPkg = pkg; showAnkiPicker = true; menuFor = null
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Infos de l'app", ghost = true) { appInfo(ctx, pkg); menuFor = null }
            Spacer(Modifier.height(10.dp))
            if (system) {
                Text(
                    "App système : Android interdit la désinstallation. Passe par Infos de l'app " +
                        "pour la désactiver.",
                    color = Bw.G4, fontSize = 11.sp, lineHeight = 18.sp
                )
            } else {
                BwButton("Désinstaller") {
                    uninstallApp(ctx, pkg)
                    menuFor = null // le retour dans le launcher rafraîchit la liste
                }
            }

            Spacer(Modifier.height(18.dp))
            BwButton("Annuler", ghost = true) { menuFor = null }
            Spacer(Modifier.height(40.dp))
        }
    }

    /* ----- Overlay : raccourcis d'une app (appui long façon Android) ----- */
    shortcutsFor?.let { pkg ->
        val shortcuts = remember(pkg) { shortcutsOf(ctx, pkg) }
        Column(Modifier.fillMaxSize().background(Bw.Black).windowInsetsPadding(WindowInsets.systemBars).padding(24.dp)) {
            Spacer(Modifier.height(30.dp))
            Label("Raccourcis — ${(labelOf[pkg] ?: pkg).lowercase()}", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            if (shortcuts.isEmpty()) {
                Text("Cette app n'expose aucun raccourci.", color = Bw.G4, fontSize = 13.sp)
            }
            LazyColumn(Modifier.weight(1f)) {
                items(shortcuts) { s ->
                    Text(
                        shortcutLabel(s).lowercase(),
                        color = Bw.White, fontSize = 17.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { startShortcut(ctx, s); shortcutsFor = null }
                            .padding(vertical = 10.dp)
                    )
                }
            }
            BwButton("Fermer", ghost = true) { shortcutsFor = null }
            Spacer(Modifier.height(14.dp))
        }
    }

    /* ----- Choix / création de dossier ----- */
    pickFolderFor?.let { pkg ->
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Label("Dans quel dossier ?")
            Spacer(Modifier.height(16.dp))
            folderNames.forEach { name ->
                BwButton(name, ghost = true) { addToFolder(pkg, name); pickFolderFor = null }
                Spacer(Modifier.height(8.dp))
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = newFolderName, onValueChange = { newFolderName = it },
                label = { Text("NOUVEAU DOSSIER", fontSize = 10.sp, letterSpacing = 2.sp) },
                modifier = Modifier.fillMaxWidth(), colors = bwFieldColors()
            )
            Spacer(Modifier.height(10.dp))
            BwButton("Créer et ajouter", enabled = newFolderName.isNotBlank()) {
                addToFolder(pkg, newFolderName.trim()); newFolderName = ""; pickFolderFor = null
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Annuler", ghost = true) { pickFolderFor = null }
        }
    }

    /* ----- Overlay : consultation / gestion du contenu d'un dossier ----- */
    openFolder?.let { name ->
        val list = Store.grid()
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == name }
        val apps = folder?.optJSONArray("apps") ?: JSONArray()
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(24.dp)
        ) {
            Spacer(Modifier.height(20.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    name.uppercase(),
                    color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
                )
                Text(
                    "FERMER",
                    color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                    modifier = Modifier
                        .border(1.dp, Bw.G3)
                        .clickable { openFolder = null }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
            Spacer(Modifier.height(16.dp))
            if (apps.length() == 0) {
                Text(
                    "Ce dossier est vide. Dans APPS, fais un appui long sur une app pour l'ajouter.",
                    color = Bw.G4, fontSize = 13.sp, lineHeight = 20.sp
                )
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(apps.length()) { idx ->
                        val pkg = apps.getString(idx)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { launch(pkg); openFolder = null },
                                    onLongClick = { menuFor = pkg }
                                )
                                .padding(vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                (labelOf[pkg] ?: pkg).lowercase(),
                                color = Bw.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                "RETIRER",
                                color = Bw.G4, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                modifier = Modifier
                                    .border(1.dp, Bw.G3)
                                    .clickable {
                                        val kept = JSONArray()
                                        for (j in 0 until apps.length()) {
                                            if (j != idx) kept.put(apps.getString(j))
                                        }
                                        folder?.put("apps", kept)
                                        Store.saveGrid(list)
                                        layoutVersion++
                                        Flash.show("App retirée du dossier")
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            BwButton("Supprimer ce dossier", ghost = true) {
                removeFolder(name)
            }
        }
    }

    /* ----- Overlay : création d'un nouveau dossier depuis l'accueil ----- */
    if (showNewFolderDialog) {
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                "CRÉER UN DOSSIER",
                color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
            )
            Spacer(Modifier.height(16.dp))
            OutlinedTextField(
                value = newFolderNameInput,
                onValueChange = { newFolderNameInput = it },
                label = { Text("NOM DU DOSSIER", fontSize = 10.sp, letterSpacing = 2.sp) },
                modifier = Modifier.fillMaxWidth(),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp),
                singleLine = true
            )
            Spacer(Modifier.height(16.dp))
            BwButton("Créer", enabled = newFolderNameInput.isNotBlank()) {
                val name = newFolderNameInput.trim()
                val list = Store.grid().toMutableList()
                if (list.none { it.optString("type") == "folder" && it.optString("name") == name }) {
                    val (c, r) = act.findFreeSlot(list, 2, 1)
                    list.add(
                        JSONObject()
                            .put("type", "folder")
                            .put("name", name)
                            .put("apps", JSONArray())
                            .put("c", c)
                            .put("r", r)
                            .put("w", 2)
                            .put("h", 1)
                    )
                    Store.saveGrid(list)
                    layoutVersion++
                    Flash.show("Dossier créé")
                } else {
                    Flash.show("Un dossier avec ce nom existe déjà")
                }
                newFolderNameInput = ""
                showNewFolderDialog = false
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Annuler", ghost = true) {
                newFolderNameInput = ""
                showNewFolderDialog = false
            }
        }
    }

    /* ----- Visite guidée (par-dessus tout, à la première ouverture) ----- */
    if (!onboarded && section == null) {
        TourOverlay(
            state = tourState,
            onOpenPlan = { Store.setOnboarded(); onboarded = true; goPlanAfterOnb = true },
            onFinish = { Store.setOnboarded(); onboarded = true },
            // le bloc créé pendant la visite doit apparaître derrière le voile, tout de suite
            onDataChanged = { dataVersion++; pushAsync() }
        )
    }

    /* ----- Suppression de compte : définitive, donc confirmée en toutes lettres ----- */
    if (askDelete) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Label("Supprimer mon compte", color = Bw.White)
            Spacer(Modifier.height(14.dp))
            Text(
                "Ton compte, tes blocs, tes notes et leurs pièces jointes seront effacés " +
                    "définitivement. Aucune copie n'est conservée, il n'y a pas de retour " +
                    "en arrière.",
                color = Bw.G5, fontSize = 14.sp, lineHeight = 21.sp
            )
            Spacer(Modifier.height(18.dp))
            Text("Écris SUPPRIMER pour confirmer.", color = Bw.G4, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = deleteWord, onValueChange = { deleteWord = it },
                modifier = Modifier.fillMaxWidth(), colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(18.dp))
            BwButton(
                if (deleting) "Suppression…" else "Supprimer définitivement",
                enabled = deleteWord.trim().uppercase() == "SUPPRIMER" && !deleting
            ) {
                deleting = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { deleteOwnAccount() }
                    deleting = false
                    if (ok) {
                        Store.clearSession()
                        askDelete = false; deleteWord = ""
                        Flash.show("Compte supprimé")
                        section = null
                    } else {
                        Flash.show("Échec de la suppression")
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Annuler", ghost = true) { askDelete = false; deleteWord = "" }
        }
    }

    /* ----- Retours d'action (« c'est fait ») — toujours en dernier : au-dessus de tout ----- */
    FlashHost()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BlockContent(
    item: JSONObject,
    isEditMode: Boolean,
    onLaunch: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    onLongClick: () -> Unit,
    widgetHost: android.appwidget.AppWidgetHost,
    awm: android.appwidget.AppWidgetManager,
    labelOf: Map<String, String>
) {
    val type = item.optString("type")
    val w = item.optInt("w", 1)
    val h = item.optInt("h", 1)

    when (type) {
        "app" -> {
            val pkg = item.optString("pkg")
            val label = (labelOf[pkg] ?: pkg).lowercase()
            Box(
                Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        enabled = !isEditMode,
                        onClick = { onLaunch(pkg) },
                        onLongClick = onLongClick
                    )
                    .padding(8.dp),
                contentAlignment = if (w == 1 && h == 1) Alignment.Center else Alignment.CenterStart
            ) {
                Text(
                    text = label,
                    color = Bw.White,
                    fontSize = when {
                        w == 1 && h == 1 -> 12.sp
                        w == 2 && h == 1 -> 15.sp
                        w >= 3 && h == 1 -> 20.sp
                        else -> 17.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (h == 1) (if (w == 1) 2 else 1) else 3,
                    textAlign = if (w == 1 && h == 1) TextAlign.Center else TextAlign.Start
                )
            }
        }
        "folder" -> {
            val name = item.optString("name")
            val apps = item.optJSONArray("apps") ?: JSONArray()
            Column(
                Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        enabled = !isEditMode,
                        onClick = { onOpenFolder(name) },
                        onLongClick = onLongClick
                    )
                    .padding(8.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "▾ " + name.lowercase(),
                    color = Bw.G5,
                    fontSize = when {
                        w == 1 && h == 1 -> 12.sp
                        w >= 3 -> 18.sp
                        else -> 15.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Text(
                    text = "${apps.length()} app" + if (apps.length() > 1) "s" else "",
                    color = Bw.G4,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
        "widget" -> {
            val id = item.optInt("id")
            val info = awm.getAppWidgetInfo(id)
            if (info != null) {
                AndroidView(
                    factory = { c ->
                        widgetHost.createView(c.applicationContext, id, info)
                    },
                    update = { view ->
                        runCatching {
                            val wDp = (w * 90)
                            val hDp = (h * 88)
                            view.updateAppWidgetSize(
                                android.os.Bundle(),
                                wDp, hDp, wDp, hDp
                            )
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

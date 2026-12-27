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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.zIndex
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
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            pkgReceiver,
            android.content.IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addAction(Intent.ACTION_PACKAGE_CHANGED)
                addDataScheme("package")
            },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
        )
        Store.migrateCalendarKey()       // `cal_sync` (synchronisée à tort) → `wl_calendars`
        // Les pièces jointes d'avant la v4.1 n'ont pas de clé distante : on les téléverse
        // en tâche de fond, une fois, sans rien demander. Silencieux si hors ligne.
        val appCtx = applicationContext
        Thread { runCatching { MediaSync.pushPending(appCtx) } }.start()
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
        CalPublish.sync(this)
        // NE PAS rafraîchir la liste d'apps ici : le faire à chaque retour (recents,
        // clic en dehors du menu des apps ouvertes…) gelait l'accueil le temps de
        // recharger tous les labels. Le BroadcastReceiver PACKAGE_ADDED/REMOVED/CHANGED
        // couvre déjà toute vraie installation / désinstallation / désactivation.
        if (Store.focusActive()) startActivity(Intent(this, BlockerActivity::class.java))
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

    fun findFreeSlot(list: List<JSONObject>, w: Int, h: Int): Pair<Int, Int> =
        HomeGrid.findFirstFree(HomeGrid.toSlots(list), w, h)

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

    fun commitGridMove(
        baseItems: List<JSONObject>,
        key: String,
        startC: Int,
        startR: Int,
        targetC: Int,
        targetR: Int
    ) {
        val resolved = HomeGrid.resolveMove(
            HomeGrid.toSlots(baseItems), key, startC, startR, targetC, targetR
        )
        Store.saveGrid(HomeGrid.applySlots(baseItems, resolved))
        widgetsVersion.intValue++
    }

    fun commitGridResize(
        baseItems: List<JSONObject>,
        key: String,
        newW: Int,
        newH: Int
    ) {
        val resolved = HomeGrid.resolveResize(HomeGrid.toSlots(baseItems), key, newW, newH)
        Store.saveGrid(HomeGrid.applySlots(baseItems, resolved))
        widgetsVersion.intValue++
    }

    /** Déplace/redimensionne sur la grille en poussant les éléments qui gêneraient. */
    fun adjustGridItem(key: String, dc: Int, dr: Int, dw: Int, dh: Int) {
        val list = Store.grid()
        val resolved = HomeGrid.resolveAdjust(HomeGrid.toSlots(list), key, dc, dr, dw, dh)
        Store.saveGrid(HomeGrid.applySlots(list, resolved))
        widgetsVersion.intValue++
    }

    fun compactGrid() {
        val list = Store.grid()
        val resolved = HomeGrid.compact(HomeGrid.toSlots(list))
        Store.saveGrid(HomeGrid.applySlots(list, resolved))
        widgetsVersion.intValue++
        Flash.show("Accueil compacté")
    }

    fun sanitizeGridIfNeeded() {
        val list = Store.grid()
        val slots = HomeGrid.toSlots(list)
        val clean = HomeGrid.sanitize(slots)
        if (clean != slots) {
            Store.saveGrid(HomeGrid.applySlots(list, clean))
            widgetsVersion.intValue++
        }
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
    try {
        ctx.startActivity(newTask(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))))
    } catch (e: Exception) {
        try {
            ctx.startActivity(
                newTask(
                    Intent(
                        Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")
                    )
                )
            )
        } catch (_: Exception) {}
    }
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
    var pickingAppsForHome by remember { mutableStateOf(false) }
    var appsFilter by remember { mutableStateOf("all") } // all / pinned / focus
    var showAnkiPicker by remember { mutableStateOf(false) }
    var showClockPicker by remember { mutableStateOf(false) }
    var blockMenu by remember { mutableStateOf<Int?>(null) } // appui long sur un bloc du jour
    var editWidget by remember { mutableStateOf<Int?>(null) } // ✎ sur un widget
    var isEditMode by remember { mutableStateOf(false) }     // mode organisation de la grille
    var selectedKey by remember { mutableStateOf<String?>(null) } // bloc sélectionné
    val homeDrag = remember { HomeDragState() }       // glissement en cours sur l'accueil
    var hideDoneToday by rememberSaveable { mutableStateOf(false) }
    var silenceTick by remember { mutableIntStateOf(0) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var folderMenuFor by remember { mutableStateOf<String?>(null) }
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var renameFolderInput by remember { mutableStateOf("") }
    var folderAddApps by remember { mutableStateOf<String?>(null) }
    var folderAppSearch by remember { mutableStateOf("") }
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
    val haptic = LocalHapticFeedback.current

    // Nettoie d'éventuels chevauchements préexistants dans la grille
    LaunchedEffect(Unit) {
        (ctx as LauncherActivity).sanitizeGridIfNeeded()
        layoutVersion++
    }

    // geste home (ou retour) → tout refermer, accueil nu.
    // Le premier passage est ignoré : à la recréation de l'activité (retour caméra…),
    // l'effet se relance et refermait la section restaurée.
    var homeSigSeen by remember { mutableStateOf(false) }
    val homeSig = LauncherActivity.homeSignal.intValue
    LaunchedEffect(homeSig) {
        if (!homeSigSeen) { homeSigSeen = true; return@LaunchedEffect }
        section = null; showAll = false; pickingAppsForHome = false
        showAnkiPicker = false; showClockPicker = false
        menuFor = null; pickFolderFor = null; showPerms = false; blockMenu = null; editWidget = null
        shortcutsFor = null; widgetPkg = null; widgetAppPick = null; widgetSearch = ""
        isEditMode = false; selectedKey = null; openFolder = null; showNewFolderDialog = false
        folderMenuFor = null; renamingFolder = null; folderAddApps = null; folderAppSearch = ""
        homeDrag.reset()
    }

    // le launcher tourne sans fin : le passage à minuit doit déclencher l'audit du streak
    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000); tick++
            if (Store.auditStreak()) dataVersion++
        }
    }
    val realtimeOwner = remember { Any() }
    DisposableEffect(realtimeOwner) {
        Supa.startRealtime(realtimeOwner) {
            dataVersion++
            Notifs.schedule(ctx)
        }
        onDispose { Supa.stopRealtime(realtimeOwner) }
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
    fun pushAsync() { Supa.tryPushAsync(); Notifs.schedule(ctx) }

    fun launch(pkg: String) {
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
        act.removeGridItem("app_$pkg")
        layoutVersion++
    }

    fun renameFolder(oldName: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank() || trimmed == oldName) return
        val list = Store.grid().toMutableList()
        if (list.any { it.optString("type") == "folder" && it.optString("name") == trimmed }) {
            Flash.show("Un dossier avec ce nom existe déjà")
            return
        }
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == oldName } ?: return
        folder.put("name", trimmed)
        Store.saveGrid(list)
        if (openFolder == oldName) openFolder = trimmed
        if (selectedKey == "folder_$oldName") selectedKey = "folder_$trimmed"
        layoutVersion++
        Flash.show("Dossier renommé")
    }

    fun toggleAppInFolder(pkg: String, folderName: String) {
        val list = Store.grid().toMutableList()
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == folderName } ?: return
        val apps = folder.optJSONArray("apps") ?: JSONArray()
        val kept = JSONArray()
        var removed = false
        for (j in 0 until apps.length()) {
            val p = apps.getString(j)
            if (p == pkg) removed = true else kept.put(p)
        }
        if (!removed) kept.put(pkg)
        folder.put("apps", kept)
        Store.saveGrid(list)
        layoutVersion++
        Flash.show(if (removed) "Retirée de $folderName" else "Ajoutée à $folderName")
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
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom
        ) {
            val now = remember(tick) { Date() }
            Column {
                Text(
                    SimpleDateFormat("HH:mm", Locale.FRANCE).format(now),
                    color = Bw.White, fontSize = 50.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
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
            val silenced = remember(tick, silenceTick, homeSig) { isSilenced(ctx) }
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    "STREAK : $streak",
                    color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    modifier = Modifier
                        .tourAnchor(tourState, "streak")
                        .border(1.dp, Bw.G4)
                        .clickable { section = "streak" }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                )
                Text(
                    if (silenced) "SILENCE ON" else "SON",
                    color = if (silenced) Bw.Black else Bw.G4,
                    fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                    modifier = Modifier
                        .then(if (silenced) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                        .clickable {
                            toggleSilence(ctx)
                            silenceTick++
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .tourAnchor(tourState, "now")
                .clickable { section = "plan" },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                when {
                    blocks.isEmpty() -> "RIEN DE PLANIFIÉ — PLANIFIER"
                    target != null -> {
                        val tb = blocks[target]
                        val prefix = if (tb.time.isNotBlank()) "${tb.time} · " else ""
                        "› $prefix${tb.name.uppercase()}"
                    }
                    else -> "JOURNÉE TERMINÉE · ${blocks.size}/${blocks.size}"
                },
                color = if (target != null) Bw.White else Bw.G4,
                fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (target != null && blocks[target].nn) {
                Spacer(Modifier.width(8.dp))
                Text(
                    "NN", color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 4.dp, vertical = 1.dp)
                )
            }
        }
        if (target != null) {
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
                    .padding(vertical = 11.dp)
            )
        }
        Spacer(Modifier.height(16.dp))

        /* À venir : uniquement l'inhabituel — événements NON récurrents, strictement futurs,
           3 max, ordre chronologique. (Aujourd'hui = déjà des blocs cochables du plan.) */
        val upcoming = remember(dataVersion, tick) {
            Store.events()
                .filter { it.optString("rec", "none") == "none" && it.optString("d") > Store.dateKey(0) }
                .sortedWith(compareBy({ it.optString("d") }, { it.optString("t") }))
                .take(3)
        }

        /* ----- Blocs du jour + agenda + apps ----- */
        LazyColumn(Modifier.weight(1f), userScrollEnabled = homeDrag.key == null) {
            if (blocks.isNotEmpty()) {
                val doneCount = blocks.count { it.id in checks }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp)
                            .tourAnchor(tourState, "today"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Label("Aujourd'hui")
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (doneCount > 0) {
                                Text(
                                    if (hideDoneToday) "VOIR FAITS ($doneCount)" else "MASQUER FAITS",
                                    color = Bw.G4, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                    modifier = Modifier
                                        .border(1.dp, Bw.G3)
                                        .clickable { hideDoneToday = !hideDoneToday }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Label("$doneCount / ${blocks.size}", color = Bw.G5)
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(2.dp).background(Bw.G2)) {
                        Box(
                            Modifier
                                .fillMaxWidth(
                                    (doneCount.toFloat() / blocks.size).coerceIn(0f, 1f)
                                )
                                .height(2.dp)
                                .background(Bw.White)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
                val visibleIndexed = blocks.mapIndexed { idx, b -> idx to b }
                    .filter { (_, b) -> !hideDoneToday || b.id !in checks }
                if (visibleIndexed.isEmpty()) {
                    item {
                        Text(
                            "Tous les blocs du jour sont cochés ✓",
                            color = Bw.G4, fontSize = 11.sp, letterSpacing = 1.sp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { hideDoneToday = false }
                                .padding(vertical = 8.dp)
                        )
                    }
                } else {
                    items(visibleIndexed, key = { (i, b) -> "${b.id}_$i" }) { (i, b) ->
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
                                .padding(vertical = 5.dp),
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
                }
                item { Spacer(Modifier.height(14.dp)) }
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
                            .padding(vertical = 5.dp),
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
                item { Spacer(Modifier.height(14.dp)) }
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
                val whitelist = remember(dataVersion, layoutVersion, menuFor, showAll) { Store.whitelist() }

                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Label("Accueil")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "+ APP",
                            color = Bw.G5, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            modifier = Modifier
                                .border(1.dp, Bw.G3)
                                .clickable { pickingAppsForHome = true; showAll = true; search = "" }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        Text(
                            "✎ ORGANISER",
                            color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                            modifier = Modifier
                                .border(1.dp, Bw.G4)
                                .clickable { selectedKey = null; isEditMode = true }
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (liveItems.isEmpty()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, Bw.G2)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "Aucune app ou widget épinglé à l'accueil.",
                            color = Bw.G4, fontSize = 12.sp, textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "+ AJOUTER DES APPS",
                            color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                            modifier = Modifier
                                .background(Bw.White)
                                .clickable { pickingAppsForHome = true; showAll = true; search = "" }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        )
                    }
                } else {
                    HomeGridView(
                        items = liveItems,
                        editing = isEditMode,
                        drag = homeDrag,
                        onLift = { key -> selectedKey = key; isEditMode = true },
                        onHold = { item ->
                            // relâché sans bouger : menu pour une app ou un dossier
                            when (item.optString("type")) {
                                "app" -> { isEditMode = false; menuFor = item.optString("pkg") }
                                "folder" -> { isEditMode = false; folderMenuFor = item.optString("name") }
                            }
                        },
                        onEmptyHold = { selectedKey = null; isEditMode = true }
                    ) { item ->
                        BlockContent(
                            item = item,
                            isEditMode = false,
                            onLaunch = { pkg -> launch(pkg) },
                            onOpenFolder = { name -> openFolder = name },
                            onLongClick = {},   // l'appui long est géré par la grille
                            widgetHost = act.widgetHost,
                            awm = act.awm,
                            labelOf = labelOf,
                            whitelist = whitelist
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        /* ----- Pied : navigation vers les 5 sections ----- */
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                Triple("PLAN", "nav_plan", { section = "plan" }),
                Triple("NOTES", "nav_notes", { section = "notes" }),
                Triple("PQ?", "nav_why", { section = "why" }),
                Triple("APPS", "nav_apps", { pickingAppsForHome = false; showAll = true; search = "" }),
                Triple("STREAK", "nav_streak", { section = "streak" }),
            ).forEach { (label, anchorId, action) ->
                Text(
                    label,
                    color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .tourAnchor(tourState, anchorId)
                        .border(1.dp, Bw.G3)
                        .clickable { action() }
                        .padding(vertical = 20.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    /* ----- Éditeur de l'accueil ----- */
    if (isEditMode) {
        val gridVer = layoutVersion + act.widgetsVersion.intValue
        val editItems = remember(gridVer, pkgVersion) {
            Store.grid().filter {
                it.optString("type") != "widget" || act.awm.getAppWidgetInfo(it.optInt("id")) != null
            }
        }
        val editWhitelist = remember(dataVersion, layoutVersion) { Store.whitelist() }
        HomeEditor(
            items = editItems,
            selectedKey = selectedKey,
            onSelect = { selectedKey = it },
            drag = homeDrag,
            labelOf = labelOf,
            whitelist = editWhitelist,
            widgetHost = act.widgetHost,
            awm = act.awm,
            onCommit = { Store.saveGrid(it); layoutVersion++ },
            onAddApp = { pickingAppsForHome = true; showAll = true; search = "" },
            onAddFolder = { showNewFolderDialog = true },
            onAddWidget = { showAnkiPicker = true },
            onDone = { isEditMode = false; selectedKey = null }
        )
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

    /* ----- Overlay : toutes les apps (ou sélection rapide pour l'accueil) ----- */
    if (showAll) {
        val gridVerApps = layoutVersion + act.widgetsVersion.intValue
        val pinnedPkgs = remember(gridVerApps) {
            Store.grid().filter { it.optString("type") == "app" }.map { it.optString("pkg") }.toSet()
        }
        val whitelistPkgs = remember(menuFor, dataVersion, showAll) { Store.whitelist() }
        val filteredApps = remember(allApps, search, appsFilter, pinnedPkgs, whitelistPkgs, pickingAppsForHome) {
            allApps.filter { (pkg, label) ->
                val matchesSearch = search.isBlank() || label.contains(search, ignoreCase = true)
                val matchesFilter = when {
                    pickingAppsForHome && appsFilter == "pinned" -> pkg in pinnedPkgs
                    !pickingAppsForHome && appsFilter == "pinned" -> pkg in pinnedPkgs
                    !pickingAppsForHome && appsFilter == "focus" -> pkg in whitelistPkgs
                    else -> true
                }
                matchesSearch && matchesFilter
            }
        }

        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(20.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Label(
                    if (pickingAppsForHome) "Ajouter à l'accueil (${pinnedPkgs.size})"
                    else "Apps (${filteredApps.size})",
                    color = Bw.White
                )
                Text(
                    if (pickingAppsForHome) "✓ TERMINER" else "FERMER",
                    color = if (pickingAppsForHome) Bw.Black else Bw.G4,
                    fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    modifier = Modifier
                        .then(if (pickingAppsForHome) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                        .clickable { showAll = false; pickingAppsForHome = false; appsFilter = "all" }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("CHERCHER UNE APP", fontSize = 10.sp, letterSpacing = 2.sp) },
                singleLine = true,
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        Text(
                            "✕",
                            color = Bw.G5, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clickable { search = "" }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = if (pickingAppsForHome) ImeAction.Done else ImeAction.Go),
                keyboardActions = KeyboardActions(
                    onGo = {
                        if (!pickingAppsForHome && filteredApps.isNotEmpty()) {
                            launch(filteredApps.first().first)
                            showAll = false
                        }
                    }
                ),
                modifier = Modifier.fillMaxWidth(),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(8.dp))

            val filterTabs = if (pickingAppsForHome) {
                listOf("all" to "TOUTES", "pinned" to "À L'ACCUEIL")
            } else {
                listOf("all" to "TOUTES", "pinned" to "ACCUEIL", "focus" to "FOCUS")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                filterTabs.forEach { (key, label) ->
                    val active = appsFilter == key
                    Text(
                        label,
                        color = if (active) Bw.Black else Bw.G4,
                        fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .then(if (active) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                            .clickable { appsFilter = key }
                            .padding(vertical = 7.dp)
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            if (filteredApps.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text("Aucune application.", color = Bw.G4, fontSize = 13.sp)
                }
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(filteredApps, key = { it.first }) { (pkg, label) ->
                        val isPinned = pkg in pinnedPkgs
                        val isWhitelisted = pkg in whitelistPkgs
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = {
                                        if (pickingAppsForHome) {
                                            if (isPinned) unpin(pkg) else pinApp(pkg)
                                        } else {
                                            launch(pkg)
                                            showAll = false
                                        }
                                    },
                                    onLongClick = { menuFor = pkg }
                                )
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                label.lowercase(),
                                color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Medium,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (isWhitelisted) {
                                    Text(
                                        "FOCUS",
                                        color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                        modifier = Modifier.border(1.dp, Bw.G4).padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                                if (pickingAppsForHome) {
                                    Text(
                                        if (isPinned) "✓ ACCUEIL" else "+ ÉPINGLER",
                                        color = if (isPinned) Bw.Black else Bw.White,
                                        fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                        modifier = Modifier
                                            .then(if (isPinned) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                } else if (isPinned) {
                                    Text(
                                        "ACCUEIL",
                                        color = Bw.G4, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                        letterSpacing = 1.sp,
                                        modifier = Modifier.border(1.dp, Bw.G3).padding(horizontal = 5.dp, vertical = 2.dp)
                                    )
                                }
                                Text(
                                    "•••",
                                    color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { menuFor = pkg }
                                        .padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            BwButton(if (pickingAppsForHome) "✓ Terminer" else "Fermer", ghost = !pickingAppsForHome) {
                showAll = false
                pickingAppsForHome = false
                appsFilter = "all"
            }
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
            BwButton("Voir dans le store", ghost = true) { openStore(ctx, pkg); menuFor = null }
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

    /* ----- Overlay : menu d'un dossier (appui long sur un dossier de l'accueil) ----- */
    folderMenuFor?.let { name ->
        val count = Store.grid().find { it.optString("type") == "folder" && it.optString("name") == name }
            ?.optJSONArray("apps")?.length() ?: 0
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Label("Dossier · $count app${if (count > 1) "s" else ""}")
            Text(
                name.uppercase(),
                color = Bw.White, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
            )
            Spacer(Modifier.height(22.dp))
            BwButton("Ouvrir") { openFolder = name; folderMenuFor = null }
            Spacer(Modifier.height(10.dp))
            BwButton("Ajouter des apps", ghost = true) {
                folderAddApps = name; folderAppSearch = ""; folderMenuFor = null
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Renommer", ghost = true) {
                renamingFolder = name; renameFolderInput = name; folderMenuFor = null
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Organiser sur l'accueil", ghost = true) {
                isEditMode = true; selectedKey = "folder_$name"; folderMenuFor = null
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Supprimer ce dossier", ghost = true) {
                removeFolder(name); folderMenuFor = null
            }
            Spacer(Modifier.height(14.dp))
            BwButton("Annuler", ghost = true) { folderMenuFor = null }
        }
    }

    /* ----- Overlay : renommer un dossier ----- */
    renamingFolder?.let { oldName ->
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(28.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Label("Renommer le dossier", color = Bw.White)
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = renameFolderInput,
                onValueChange = { renameFolderInput = it },
                label = { Text("NOUVEAU NOM", fontSize = 10.sp, letterSpacing = 2.sp) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(16.dp))
            BwButton("Enregistrer", enabled = renameFolderInput.isNotBlank()) {
                renameFolder(oldName, renameFolderInput)
                renamingFolder = null
                renameFolderInput = ""
            }
            Spacer(Modifier.height(10.dp))
            BwButton("Annuler", ghost = true) {
                renamingFolder = null
                renameFolderInput = ""
            }
        }
    }

    /* ----- Overlay : consultation / gestion du contenu d'un dossier ----- */
    openFolder?.let { name ->
        val gridVerF = layoutVersion + act.widgetsVersion.intValue
        val list = remember(gridVerF) { Store.grid() }
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == name }
        val apps = folder?.optJSONArray("apps") ?: JSONArray()
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(24.dp)
        ) {
            Spacer(Modifier.height(16.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        name.uppercase(),
                        color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
                    )
                    Label("${apps.length()} application${if (apps.length() > 1) "s" else ""}")
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "RENOMMER",
                        color = Bw.G5, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                        modifier = Modifier
                            .border(1.dp, Bw.G3)
                            .clickable { renamingFolder = name; renameFolderInput = name }
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                    Text(
                        "FERMER",
                        color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                        modifier = Modifier
                            .background(Bw.White)
                            .clickable { openFolder = null }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            if (apps.length() == 0) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        "Ce dossier est vide.\nTouche « + Ajouter des apps » ci-dessous.",
                        color = Bw.G4, fontSize = 13.sp, lineHeight = 20.sp, textAlign = TextAlign.Center
                    )
                }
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
                                .padding(vertical = 11.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                (labelOf[pkg] ?: pkg).lowercase(),
                                color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "•••",
                                    color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .clickable { menuFor = pkg }
                                        .padding(horizontal = 6.dp, vertical = 4.dp)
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
            }
            Spacer(Modifier.height(10.dp))
            BwButton("+ Ajouter des apps") {
                folderAddApps = name
                folderAppSearch = ""
            }
            Spacer(Modifier.height(8.dp))
            BwButton("Supprimer ce dossier", ghost = true) {
                removeFolder(name)
            }
        }
    }

    /* ----- Overlay : ajouter / retirer des apps dans un dossier en 1 tap ----- */
    folderAddApps?.let { folderName ->
        val gridVerFA = layoutVersion + act.widgetsVersion.intValue
        val inFolderPkgs = remember(gridVerFA, folderName) {
            val arr = Store.grid().find { it.optString("type") == "folder" && it.optString("name") == folderName }
                ?.optJSONArray("apps") ?: JSONArray()
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }
        val filtered = remember(allApps, folderAppSearch) {
            allApps.filter { folderAppSearch.isBlank() || it.second.contains(folderAppSearch, ignoreCase = true) }
        }
        Column(
            Modifier
                .fillMaxSize()
                .background(Bw.Black)
                .windowInsetsPadding(WindowInsets.systemBars)
                .imePadding()
                .padding(20.dp)
        ) {
            Label("Dossier ${folderName.uppercase()} — choisir les apps", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = folderAppSearch,
                onValueChange = { folderAppSearch = it },
                label = { Text("CHERCHER", fontSize = 10.sp, letterSpacing = 2.sp) },
                singleLine = true,
                trailingIcon = {
                    if (folderAppSearch.isNotEmpty()) {
                        Text(
                            "✕", color = Bw.G5, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable { folderAppSearch = "" }.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(filtered, key = { it.first }) { (pkg, label) ->
                    val inside = pkg in inFolderPkgs
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { toggleAppInFolder(pkg, folderName) }
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label.lowercase(),
                            color = if (inside) Bw.White else Bw.G5,
                            fontSize = 17.sp,
                            fontWeight = if (inside) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            if (inside) "✓ DANS DOSSIER" else "+ AJOUTER",
                            color = if (inside) Bw.Black else Bw.G4,
                            fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            modifier = Modifier
                                .then(if (inside) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            BwButton("✓ Terminer") {
                folderAddApps = null
                folderAppSearch = ""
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
internal fun BlockContent(
    item: JSONObject,
    isEditMode: Boolean,
    onLaunch: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    onLongClick: () -> Unit,
    widgetHost: android.appwidget.AppWidgetHost,
    awm: android.appwidget.AppWidgetManager,
    labelOf: Map<String, String>,
    whitelist: Set<String>
) {
    val type = item.optString("type")
    val w = item.optInt("w", 1)
    val h = item.optInt("h", 1)

    when (type) {
        "app" -> {
            val pkg = item.optString("pkg")
            val label = (labelOf[pkg] ?: pkg).lowercase()
            val isFocusOk = pkg in whitelist
            Box(
                Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        enabled = !isEditMode,
                        onClick = { onLaunch(pkg) },
                        onLongClick = onLongClick
                    )
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                contentAlignment = if (w == 1 && h == 1) Alignment.Center else Alignment.CenterStart
            ) {
                Text(
                    text = label,
                    color = Bw.White,
                    fontSize = when {
                        w == 1 && h == 1 -> 11.sp
                        w == 2 && h == 1 -> 14.sp
                        w >= 3 && h == 1 -> 18.sp
                        else -> 16.sp
                    },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (h == 1) (if (w == 1) 2 else 1) else 3,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = if (w == 1 && h == 1) TextAlign.Center else TextAlign.Start,
                    modifier = if (isFocusOk && !isEditMode && w > 1) Modifier.padding(end = 14.dp) else Modifier
                )
                if (isFocusOk && !isEditMode) {
                    Text(
                        "•",
                        color = Bw.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.align(Alignment.TopEnd)
                    )
                }
            }
        }
        "folder" -> {
            val name = item.optString("name")
            val apps = item.optJSONArray("apps") ?: JSONArray()
            val previewNames = (0 until minOf(apps.length(), 3))
                .map { i -> (labelOf[apps.getString(i)] ?: apps.getString(i)).lowercase() }
                .joinToString(" · ")
            Column(
                Modifier
                    .fillMaxSize()
                    .combinedClickable(
                        enabled = !isEditMode,
                        onClick = { onOpenFolder(name) },
                        onLongClick = onLongClick
                    )
                    .padding(horizontal = 9.dp, vertical = 7.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "▾ " + name.lowercase(),
                        color = Bw.White,
                        fontSize = when {
                            w == 1 && h == 1 -> 11.sp
                            w >= 3 -> 17.sp
                            else -> 14.sp
                        },
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (w >= 2 && apps.length() > 0 && !isEditMode) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "${apps.length()}",
                            color = Bw.G4,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
                Text(
                    text = when {
                        apps.length() == 0 -> "vide"
                        w >= 2 -> previewNames
                        else -> "${apps.length()} app${if (apps.length() > 1) "s" else ""}"
                    },
                    color = Bw.G4,
                    fontSize = 10.sp,
                    maxLines = if (h > 1) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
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
                            val hDp = (h * 74)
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

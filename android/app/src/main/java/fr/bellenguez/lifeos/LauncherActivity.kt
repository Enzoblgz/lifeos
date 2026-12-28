package fr.bellenguez.lifeos

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class LauncherActivity : ComponentActivity() {

    companion object {
        val homeSignal = androidx.compose.runtime.mutableIntStateOf(0)
        val packagesVersion = androidx.compose.runtime.mutableIntStateOf(0)
        private const val HOST_ID = 1024
        private const val REQ_BIND = 71
        private const val REQ_CONFIG = 72
    }

    lateinit var widgetHost: android.appwidget.AppWidgetHost
    lateinit var awm: android.appwidget.AppWidgetManager
    val widgetsVersion = androidx.compose.runtime.mutableIntStateOf(0)
    private var pendingWidgetId = -1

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
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        Store.init(this)
        Store.auditStreak()
        NoteStore.purgeExpired(this)
        NoteStore.sweepOrphanMedia(this)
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
        Store.migrateCalendarKey()
        val appCtx = applicationContext
        Thread { runCatching { MediaSync.pushPending(appCtx) } }.start()
        if (Store.rawString("anki_widget_migration") == null) {
            Store.removePinnedApp("com.ichi2.anki")
            Store.putRaw("anki_widget_migration", "1")
        }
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
        Notifs.schedule(this)
        handleFocusIntent(intent)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContent {
            LifeOSTheme(useDynamicAccent = true) {
                LauncherScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!handleFocusIntent(intent)) homeSignal.intValue++
    }

    private fun handleFocusIntent(intent: Intent): Boolean {
        val id = intent.getLongExtra(Notifs.EXTRA_FOCUS_ID, -1L)
        if (id <= 0L) return false
        intent.removeExtra(Notifs.EXTRA_FOCUS_ID)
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
        if (Store.focusActive()) startActivity(Intent(this, BlockerActivity::class.java))
    }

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
            } catch (_: Exception) { commitWidget(id) }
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

    fun sanitizeGridIfNeeded() {
        val list = Store.grid()
        val slots = HomeGrid.toSlots(list)
        val clean = HomeGrid.sanitize(slots)
        if (clean != slots) {
            Store.saveGrid(HomeGrid.applySlots(list, clean))
            widgetsVersion.intValue++
        }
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

private fun newTask(i: Intent) = i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

private fun uninstallApp(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(newTask(Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:$pkg"))))
    } catch (_: Exception) { appInfo(ctx, pkg) }
}

private fun appInfo(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(
            newTask(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$pkg")))
        )
    } catch (_: Exception) {}
}

private fun openStore(ctx: Context, pkg: String) {
    try {
        ctx.startActivity(newTask(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://details?id=$pkg"))))
    } catch (_: Exception) {
        try {
            ctx.startActivity(
                newTask(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://play.google.com/store/apps/details?id=$pkg")))
            )
        } catch (_: Exception) {}
    }
}

private fun isSystemApp(ctx: Context, pkg: String): Boolean = try {
    val f = ctx.packageManager.getApplicationInfo(pkg, 0).flags
    (f and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
        (f and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
} catch (_: Exception) { false }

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
} catch (_: Exception) { emptyList() }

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
} catch (_: Exception) { key }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LauncherScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val pm = ctx.packageManager
    val haptic = LocalHapticFeedback.current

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

    var onboarded by remember { mutableStateOf(Store.onboarded()) }
    var goPlanAfterOnb by remember { mutableStateOf(false) }
    val tourState = remember { TourState() }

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
    var appsFilter by remember { mutableStateOf("all") }
    var showAnkiPicker by remember { mutableStateOf(false) }
    var showClockPicker by remember { mutableStateOf(false) }
    var blockMenu by remember { mutableStateOf<Int?>(null) }
    var isEditMode by remember { mutableStateOf(false) }
    var selectedKey by remember { mutableStateOf<String?>(null) }
    val homeDrag = remember { HomeDragState() }
    var hideDoneToday by rememberSaveable { mutableStateOf(false) }
    var silenceTick by remember { mutableIntStateOf(0) }
    var showQuickAddSheet by remember { mutableStateOf(false) }
    var showQuickAddMenu by remember { mutableStateOf(false) }
    var quickBlockName by remember { mutableStateOf("") }
    var quickBlockTime by remember { mutableStateOf("09h00–10h00") }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var newFolderNameInput by remember { mutableStateOf("") }
    var folderMenuFor by remember { mutableStateOf<String?>(null) }
    var renamingFolder by remember { mutableStateOf<String?>(null) }
    var renameFolderInput by remember { mutableStateOf("") }
    var folderAddApps by remember { mutableStateOf<String?>(null) }
    var folderAppSearch by remember { mutableStateOf("") }
    var showPerms by remember { mutableStateOf(false) }
    var section by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(goPlanAfterOnb) {
        if (goPlanAfterOnb) { section = "plan"; goPlanAfterOnb = false }
    }
    var search by remember { mutableStateOf("") }
    var openFolder by remember { mutableStateOf<String?>(null) }
    var menuFor by remember { mutableStateOf<String?>(null) }
    var shortcutsFor by remember { mutableStateOf<String?>(null) }
    var widgetPkg by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf(false) }
    var deleteWord by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf(false) }
    var widgetAppPick by remember { mutableStateOf<String?>(null) }
    var widgetSearch by remember { mutableStateOf("") }
    var pickFolderFor by remember { mutableStateOf<String?>(null) }
    var newFolderName by remember { mutableStateOf("") }
    var layoutVersion by remember { mutableIntStateOf(0) }
    var dataVersion by remember { mutableIntStateOf(0) }

    val act = ctx as LauncherActivity

    LaunchedEffect(Unit) {
        act.sanitizeGridIfNeeded()
        layoutVersion++
    }

    var homeSigSeen by remember { mutableStateOf(false) }
    val homeSig = LauncherActivity.homeSignal.intValue
    LaunchedEffect(homeSig) {
        if (!homeSigSeen) { homeSigSeen = true; return@LaunchedEffect }
        section = null; showAll = false; pickingAppsForHome = false
        showAnkiPicker = false; showClockPicker = false; showQuickAddSheet = false; showQuickAddMenu = false
        menuFor = null; pickFolderFor = null; showPerms = false; blockMenu = null
        shortcutsFor = null; widgetPkg = null; widgetAppPick = null; widgetSearch = ""
        isEditMode = false; selectedKey = null; openFolder = null; showNewFolderDialog = false
        folderMenuFor = null; renamingFolder = null; folderAddApps = null; folderAppSearch = ""
        homeDrag.reset()
    }

    LaunchedEffect(Unit) {
        while (true) {
            delay(10_000); tick++
            if (Store.auditStreak()) dataVersion++
        }
    }
    val realtimeOwner = remember { Any() }
    DisposableEffect(realtimeOwner) {
        Supa.startRealtime(realtimeOwner) { dataVersion++; Notifs.schedule(ctx) }
        onDispose { Supa.stopRealtime(realtimeOwner) }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(5000)
            val changed = withContext(Dispatchers.IO) { Supa.pollAndPull() }
            if (changed) { dataVersion++; Notifs.schedule(ctx) }
        }
    }

    fun pushAsync() { Supa.tryPushAsync(); Notifs.schedule(ctx) }
    fun launch(pkg: String) { pm.getLaunchIntentForPackage(pkg)?.let { ctx.startActivity(it) } }

    fun pinApp(pkg: String) {
        val list = Store.grid().toMutableList()
        if (list.any { it.optString("type") == "app" && it.optString("pkg") == pkg }) {
            Flash.show("Déjà à l'accueil"); return
        }
        val (c, r) = act.findFreeSlot(list, 2, 1)
        list.add(JSONObject().put("type", "app").put("pkg", pkg).put("c", c).put("r", r).put("w", 2).put("h", 1))
        Store.saveGrid(list); layoutVersion++; Flash.show("Épinglé à l'accueil")
    }

    fun unpin(pkg: String) { act.removeGridItem("app_$pkg"); layoutVersion++ }

    fun renameFolder(oldName: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isBlank() || trimmed == oldName) return
        val list = Store.grid().toMutableList()
        if (list.any { it.optString("type") == "folder" && it.optString("name") == trimmed }) {
            Flash.show("Un dossier avec ce nom existe déjà"); return
        }
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == oldName } ?: return
        folder.put("name", trimmed)
        Store.saveGrid(list)
        if (openFolder == oldName) openFolder = trimmed
        if (selectedKey == "folder_$oldName") selectedKey = "folder_$trimmed"
        layoutVersion++; Flash.show("Dossier renommé")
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
        Store.saveGrid(list); layoutVersion++
        Flash.show(if (removed) "Retirée de $folderName" else "Ajoutée à $folderName")
    }

    fun addToFolder(pkg: String, folderName: String) {
        val list = Store.grid().toMutableList()
        var folder = list.find { it.optString("type") == "folder" && it.optString("name") == folderName }
        if (folder == null) {
            val (c, r) = act.findFreeSlot(list, 2, 1)
            folder = JSONObject().put("type", "folder").put("name", folderName).put("apps", JSONArray())
                .put("c", c).put("r", r).put("w", 2).put("h", 1)
            list.add(folder)
        }
        val targetFolder = folder ?: return
        val apps = targetFolder.getJSONArray("apps")
        for (j in 0 until apps.length()) {
            if (apps.getString(j) == pkg) { Flash.show("Déjà dans $folderName"); return }
        }
        apps.put(pkg)
        Store.saveGrid(list); layoutVersion++; Flash.show("Ajouté à $folderName")
    }

    fun removeFolder(name: String) {
        val list = Store.grid().toMutableList()
        list.removeAll { it.optString("type") == "folder" && it.optString("name") == name }
        Store.saveGrid(list); layoutVersion++; Flash.show("Dossier supprimé")
        if (openFolder == name) openFolder = null
    }

    val folderNames = remember(layoutVersion, pkgVersion, act.widgetsVersion.intValue) {
        Store.grid().filter { it.optString("type") == "folder" }.map { it.optString("name") }
    }

    val blocks = remember(tick, dataVersion, homeSig) { Schedule.today() }
    val checks = remember(tick, dataVersion, homeSig) { Store.checks() }
    val target = remember(tick, dataVersion, homeSig) { Schedule.focusTarget(blocks, checks) }

    fun startFocusOn(idx: Int) {
        val block = blocks.getOrNull(idx) ?: return
        if (!hasUsageAccess(ctx) || !canOverlay(ctx)) showPerms = true
        else {
            Store.startFocus(block.id)
            ctx.startForegroundService(Intent(ctx, FocusService::class.java))
            ctx.startActivity(Intent(ctx, BlockerActivity::class.java))
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(LifePalette.Bg)
            .pointerInput(Unit) {
                var drag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { drag = 0f },
                    onHorizontalDrag = { _, amount -> drag += amount },
                    onDragEnd = { if (drag > 140f) expandNotifications(ctx) }
                )
            }
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(horizontal = Space.lg)
    ) {
        Spacer(Modifier.height(Space.md))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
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
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(
                    "STREAK · $streak",
                    color = Bw.Black, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp,
                    modifier = Modifier
                        .tourAnchor(tourState, "streak")
                        .clip(RoundedCornerShape(50))
                        .background(Bw.White, RoundedCornerShape(50))
                        .clickable { section = "streak" }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                )
                Text(
                    if (silenced) "SILENCE ON" else "SON ACTIF",
                    color = if (silenced) Bw.Black else Bw.G5,
                    fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .then(
                            if (silenced) Modifier.background(Bw.White, RoundedCornerShape(50))
                            else Modifier.background(LifePalette.Surface, RoundedCornerShape(50)).border(CardBorder, RoundedCornerShape(50))
                        )
                        .clickable { toggleSilence(ctx); silenceTick++ }
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        LifeCard(
            modifier = Modifier.fillMaxWidth().tourAnchor(tourState, "now"),
            onClick = { section = "plan" }
        ) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        blocks.isEmpty() -> "RIEN DE PLANIFIÉ — PLANIFIER"
                        target != null -> {
                            val tb = blocks[target]
                            val prefix = if (tb.time.isNotBlank()) "${tb.time} · " else ""
                            "$prefix${tb.name.uppercase()}"
                        }
                        else -> "JOURNÉE TERMINÉE · ${blocks.size}/${blocks.size}"
                    },
                    color = if (target != null) Bw.White else Bw.G5,
                    fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 0.5.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (target != null && blocks[target].nn) {
                    Spacer(Modifier.width(Space.sm))
                    Text(
                        "NN", color = Bw.Black, fontSize = 9.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                        modifier = Modifier.background(Bw.White, RoundedCornerShape(50)).padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
            if (target != null) {
                Spacer(Modifier.height(12.dp))
                Text(
                    "ENTRER EN FOCUS",
                    color = MaterialTheme.colorScheme.onPrimary, fontSize = 11.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .tourAnchor(tourState, "focus_btn")
                        .clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50))
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            startFocusOn(target)
                        }
                        .padding(vertical = 12.dp)
                )
            }
        }
        Spacer(Modifier.height(Space.md))

        val upcoming = remember(dataVersion, tick) {
            Store.events()
                .filter { it.optString("rec", "none") == "none" && it.optString("d") > Store.dateKey(0) }
                .sortedWith(compareBy({ it.optString("d") }, { it.optString("t") }))
                .take(3)
        }

        LazyColumn(Modifier.weight(1f), userScrollEnabled = homeDrag.key == null) {
            if (blocks.isNotEmpty()) {
                val doneCount = blocks.count { it.id in checks }
                item {
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 6.dp).tourAnchor(tourState, "today"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Label("Aujourd'hui")
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (doneCount > 0) {
                                Text(
                                    if (hideDoneToday) "VOIR FAITS ($doneCount)" else "MASQUER FAITS",
                                    color = Bw.G5, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(LifePalette.Surface, RoundedCornerShape(50))
                                        .border(CardBorder, RoundedCornerShape(50))
                                        .clickable { hideDoneToday = !hideDoneToday }
                                        .padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                            Label("$doneCount / ${blocks.size}", color = Bw.G5)
                        }
                    }
                    Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(50)).background(LifePalette.SurfaceHi)) {
                        Box(
                            Modifier
                                .fillMaxWidth((doneCount.toFloat() / blocks.size).coerceIn(0f, 1f))
                                .height(5.dp)
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                    Spacer(Modifier.height(Space.sm))
                }
                val visibleIndexed = blocks.mapIndexed { idx, b -> idx to b }.filter { (_, b) -> !hideDoneToday || b.id !in checks }
                if (visibleIndexed.isEmpty()) {
                    item {
                        Text(
                            "Tous les blocs du jour sont cochés ✓",
                            color = Bw.G5, fontSize = 12.sp, textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(LifePalette.Surface, RoundedCornerShape(16.dp))
                                .border(CardBorder, RoundedCornerShape(16.dp))
                                .clickable { hideDoneToday = false }
                                .padding(vertical = 14.dp)
                        )
                    }
                } else {
                    items(visibleIndexed, key = { (i, b) -> "${b.id}_$i" }) { (i, b) ->
                        val done = b.id in checks
                        val cardShape = RoundedCornerShape(15.dp)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(cardShape)
                                .background(if (done) LifePalette.Bg else LifePalette.Surface, cardShape)
                                .border(CardBorder, cardShape)
                                .combinedClickable(
                                    onClick = {
                                        if (!Store.focusActive()) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            Store.setCheck(b.id, !done)
                                            dataVersion++; pushAsync()
                                        }
                                    },
                                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); blockMenu = i }
                                )
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(20.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .then(if (done) Modifier.background(Bw.White) else Modifier.border(1.5.dp, Bw.G4, RoundedCornerShape(6.dp))),
                                contentAlignment = Alignment.Center
                            ) {
                                if (done) Text("✕", color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black)
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(b.time, color = Bw.G5, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(74.dp))
                            Text(
                                b.name.uppercase(),
                                color = if (done) Bw.G4 else Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                textDecoration = if (done) TextDecoration.LineThrough else null,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                            )
                            if (b.nn) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "NN", color = if (done) Bw.G4 else Bw.Black, fontSize = 8.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp,
                                    modifier = Modifier
                                        .then(if (done) Modifier.border(1.dp, Bw.G3, RoundedCornerShape(50)) else Modifier.background(Bw.White, RoundedCornerShape(50)))
                                        .padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(14.dp)) }
            }

            if (upcoming.isNotEmpty()) {
                item { Label("À venir", modifier = Modifier.padding(bottom = 4.dp)) }
                items(upcoming) { e ->
                    Row(Modifier.fillMaxWidth().clickable { section = "plan" }.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(frDate(e.optString("d")), color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.width(86.dp))
                        Text(e.optString("t"), color = Bw.G4, fontSize = 10.sp, modifier = Modifier.width(48.dp))
                        Text(e.optString("n").uppercase(), color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    }
                }
                item { Spacer(Modifier.height(14.dp)) }
            }

            item {
                val gridVer = layoutVersion + act.widgetsVersion.intValue
                val liveItems = remember(gridVer, pkgVersion) {
                    Store.grid().filter { it.optString("type") != "widget" || act.awm.getAppWidgetInfo(it.optInt("id")) != null }
                }
                val whitelist = remember(dataVersion, layoutVersion, menuFor, showAll) { Store.whitelist() }

                Row(Modifier.fillMaxWidth().padding(bottom = Space.sm), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Label("Accueil")
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "+ APP", color = Bw.G5, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(LifePalette.Surface).border(CardBorder, RoundedCornerShape(8.dp))
                                .clickable { pickingAppsForHome = true; showAll = true; search = "" }.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                        Text(
                            "✎ ORGANISER", color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(LifePalette.Surface).border(CardBorder, RoundedCornerShape(8.dp))
                                .clickable { selectedKey = null; isEditMode = true }.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }

                if (liveItems.isEmpty()) {
                    LifeCard(modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Aucune app ou widget épinglé à l'accueil.", color = Bw.G4, fontSize = 12.sp, textAlign = TextAlign.Center)
                            Spacer(Modifier.height(10.dp))
                            Text(
                                "+ AJOUTER DES APPS", color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                                modifier = Modifier.clip(RoundedCornerShape(50)).background(Bw.White)
                                    .clickable { pickingAppsForHome = true; showAll = true; search = "" }.padding(horizontal = 14.dp, vertical = 8.dp)
                            )
                        }
                    }
                } else {
                    HomeGridView(
                        items = liveItems, editing = isEditMode, drag = homeDrag,
                        onLift = { key -> selectedKey = key; isEditMode = true },
                        onHold = { item ->
                            when (item.optString("type")) {
                                "app" -> { isEditMode = false; menuFor = item.optString("pkg") }
                                "folder" -> { isEditMode = false; folderMenuFor = item.optString("name") }
                            }
                        },
                        onEmptyHold = { selectedKey = null; isEditMode = true }
                    ) { item ->
                        BlockContent(
                            item = item, isEditMode = false,
                            onLaunch = { pkg -> launch(pkg) }, onOpenFolder = { name -> openFolder = name },
                            onLongClick = {}, widgetHost = act.widgetHost, awm = act.awm,
                            labelOf = labelOf, whitelist = whitelist
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
            }
        }

        /* ----- Thumb Zone : dock + bouton d'action rapide (+) ----- */
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                .navigationBarsPadding(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(22.dp))
                    .background(LifePalette.Surface, RoundedCornerShape(22.dp))
                    .border(CardBorder, RoundedCornerShape(22.dp))
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(
                    Triple("PLAN", "nav_plan", { section = "plan" }),
                    Triple("NOTES", "nav_notes", { section = "notes" }),
                    Triple("PQ?", "nav_why", { section = "why" }),
                    Triple("APPS", "nav_apps", { pickingAppsForHome = false; showAll = true; search = "" }),
                    Triple("STREAK", "nav_streak", { section = "streak" }),
                ).forEach { (label, anchorId, action) ->
                    Text(
                        label, color = Bw.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp,
                        textAlign = TextAlign.Center, maxLines = 1,
                        modifier = Modifier.weight(1f).tourAnchor(tourState, anchorId)
                            .clip(RoundedCornerShape(16.dp)).background(LifePalette.SurfaceHi, RoundedCornerShape(16.dp))
                            .clickable { action() }.padding(vertical = 15.dp)
                    )
                }
            }
            Box(
                Modifier
                    .size(54.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        showQuickAddMenu = true
                    },
                contentAlignment = Alignment.Center
            ) {
                Text("+", color = MaterialTheme.colorScheme.onPrimary, fontSize = 24.sp, fontWeight = FontWeight.Black)
            }
        }
    }

    if (showQuickAddMenu) {
        LifeBottomSheet(onDismiss = { showQuickAddMenu = false }) {
            Label("Ajouter", color = Bw.White)
            Spacer(Modifier.height(12.dp))
            BwButton("Note rapide") {
                showQuickAddMenu = false
                Flash.show("Note rapide : bientôt disponible")
            }
            Spacer(Modifier.height(Space.sm))
            BwButton("Bloc") {
                showQuickAddMenu = false
                showQuickAddSheet = true
            }
        }
    }

    if (showQuickAddSheet) {
        LifeBottomSheet(onDismiss = { showQuickAddSheet = false }) {
            Label("Ajout rapide — bloc d'aujourd'hui", color = Bw.White)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                value = quickBlockTime, onValueChange = { quickBlockTime = it },
                label = { Text("HEURES", fontSize = 10.sp, letterSpacing = 2.sp) },
                singleLine = true, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors()
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = quickBlockName, onValueChange = { quickBlockName = it },
                label = { Text("NOM DU BLOC", fontSize = 10.sp, letterSpacing = 2.sp) },
                singleLine = true, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors()
            )
            Spacer(Modifier.height(Space.md))
            BwButton("Ajouter à aujourd'hui", enabled = quickBlockName.isNotBlank()) {
                val curList = Schedule.today().toMutableList()
                curList.add(Block(quickBlockTime.trim().ifBlank { "09h00–10h00" }, quickBlockName.trim(), "perso"))
                Schedule.saveDayPlan(Store.dateKey(0), curList)
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                quickBlockName = ""; showQuickAddSheet = false
                dataVersion++; pushAsync(); Flash.show("Bloc ajouté")
            }
        }
    }

    if (isEditMode) {
        val gridVer = layoutVersion + act.widgetsVersion.intValue
        val editItems = remember(gridVer, pkgVersion) {
            Store.grid().filter { it.optString("type") != "widget" || act.awm.getAppWidgetInfo(it.optInt("id")) != null }
        }
        val editWhitelist = remember(dataVersion, layoutVersion) { Store.whitelist() }
        HomeEditor(
            items = editItems, selectedKey = selectedKey, onSelect = { selectedKey = it }, drag = homeDrag,
            labelOf = labelOf, whitelist = editWhitelist, widgetHost = act.widgetHost, awm = act.awm,
            onCommit = { Store.saveGrid(it); layoutVersion++ },
            onAddApp = { pickingAppsForHome = true; showAll = true; search = "" },
            onAddFolder = { showNewFolderDialog = true },
            onAddWidget = { showAnkiPicker = true },
            onDone = { isEditMode = false; selectedKey = null }
        )
    }

    section?.let { s ->
        Column(Modifier.fillMaxSize().background(LifePalette.Bg).windowInsetsPadding(WindowInsets.systemBars).imePadding()) {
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
            if (s == "streak" && Store.session() != null) {
                Text("SUPPRIMER MON COMPTE", color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clickable { askDelete = true }.padding(vertical = 12.dp))
            }
            if (s == "streak") {
                Text("REVOIR LA VISITE GUIDÉE", color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().clickable { Store.clearOnboarded(); onboarded = false; section = null }.padding(vertical = 12.dp))
            }
            Text("FERMER", color = Bw.G4, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clickable { section = null }.padding(vertical = 14.dp))
        }
    }

    if (showPerms) {
        LifeBottomSheet(onDismiss = { showPerms = false }) { PermissionsSheet(onDone = { showPerms = false }) }
    }

    blockMenu?.let { i ->
        val b = blocks.getOrNull(i)
        if (b == null) blockMenu = null else {
            val done = b.id in checks
            var confirmPostpone by remember(i) { mutableStateOf(false) }
            fun postpone() { Store.postponeEventToTomorrow(b.id); Flash.show("Reporté à demain"); blockMenu = null; dataVersion++; pushAsync() }
            LifeBottomSheet(onDismiss = { blockMenu = null }) {
                Label(b.time)
                Text(b.name.uppercase(), color = Bw.White, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                Spacer(Modifier.height(Space.lg))
                if (confirmPostpone) {
                    Text("Bloc NON NÉGOCIABLE.\nLe reporter à demain remet ton streak à ZÉRO (${Store.streak} → 0).", color = Bw.White, fontSize = 15.sp, lineHeight = 24.sp)
                    Spacer(Modifier.height(Space.md))
                    BwButton("Reporter quand même — streak à 0") { Store.streak = 0; postpone() }
                    Spacer(Modifier.height(10.dp))
                    BwButton("Annuler", ghost = true) { confirmPostpone = false }
                } else {
                    if (!done) { BwButton("Entrer en focus dessus") { blockMenu = null; startFocusOn(i) }; Spacer(Modifier.height(10.dp)) }
                    BwButton(if (done) "Décocher" else "Cocher", ghost = true) {
                        if (!Store.focusActive()) { Store.setCheck(b.id, !done); dataVersion++; pushAsync() }
                        blockMenu = null
                    }
                    if (!done && b.id != 0L) {
                        Spacer(Modifier.height(10.dp))
                        BwButton(if (b.nn) "Reporter à demain (NN…)" else "Reporter à demain", ghost = true) {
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

    if (showClockPicker) {
        Column(Modifier.fillMaxSize().background(LifePalette.Bg).windowInsetsPadding(WindowInsets.systemBars).padding(Space.lg)) {
            Spacer(Modifier.height(30.dp))
            Label("Raccourci de l'horloge — quelle app ouvrir ?", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(allApps) { (pkg, label) ->
                    Text(label.lowercase(), color = Bw.G5, fontSize = 17.sp,
                        modifier = Modifier.fillMaxWidth().clickable { Store.putRaw("clock_shortcut", pkg); Flash.show("Horloge → ${label.lowercase()}"); showClockPicker = false }.padding(vertical = 9.dp))
                }
            }
            BwButton("Fermer", ghost = true) { showClockPicker = false }
        }
    }

    if (showAnkiPicker) {
        val chosen = widgetPkg ?: widgetAppPick
        val byApp = remember(pkgVersion) { act.awm.installedProviders.groupBy { it.provider.packageName }.toList().sortedBy { (pkg, _) -> (labelOf[pkg] ?: pkg).lowercase() } }
        val providers = remember(chosen, pkgVersion) { act.awm.installedProviders.filter { it.provider.packageName == chosen }.sortedBy { it.loadLabel(pm).lowercase() } }
        fun closePicker() { showAnkiPicker = false; widgetPkg = null; widgetAppPick = null; widgetSearch = "" }
        Column(Modifier.fillMaxSize().background(LifePalette.Bg).windowInsetsPadding(WindowInsets.systemBars).imePadding().padding(Space.lg)) {
            Spacer(Modifier.height(30.dp))
            if (chosen == null) {
                Label("Widgets — choisir une app", color = Bw.White)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(value = widgetSearch, onValueChange = { widgetSearch = it }, label = { Text("CHERCHER UNE APP", fontSize = 10.sp, letterSpacing = 2.sp) }, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors(), textStyle = TextStyle(fontSize = 15.sp))
                val shown = byApp.filter { (pkg, _) -> widgetSearch.isBlank() || (labelOf[pkg] ?: pkg).contains(widgetSearch, ignoreCase = true) }
                LazyColumn(Modifier.weight(1f)) {
                    items(shown) { (pkg, list) ->
                        Row(Modifier.fillMaxWidth().clickable { widgetAppPick = pkg }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text((labelOf[pkg] ?: pkg).lowercase(), color = Bw.White, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text("${list.size}", color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.border(1.dp, Bw.G3).padding(horizontal = 7.dp, vertical = 2.dp))
                        }
                    }
                }
            } else {
                Label("Widgets — ${(labelOf[chosen] ?: chosen).lowercase()}", color = Bw.White)
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.weight(1f)) {
                    items(providers) { info ->
                        val d = ctx.resources.displayMetrics.density
                        val wc = (((info.minWidth / d) / 90f) + 0.999f).toInt().coerceIn(1, 4)
                        val hc = (((info.minHeight / d) / 92f) + 0.999f).toInt().coerceIn(1, 3)
                        Row(Modifier.fillMaxWidth().clickable { act.addWidget(info); closePicker() }.padding(vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(info.loadLabel(pm).lowercase(), color = Bw.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
                            Text("$wc×$hc", color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (widgetPkg == null) { BwButton("← Choisir une autre app", ghost = true) { widgetAppPick = null }; Spacer(Modifier.height(Space.sm)) }
            }
            BwButton("Fermer") { closePicker() }
        }
    }

    if (showAll) {
        val gridVerApps = layoutVersion + act.widgetsVersion.intValue
        val pinnedPkgs = remember(gridVerApps) { Store.grid().filter { it.optString("type") == "app" }.map { it.optString("pkg") }.toSet() }
        val whitelistPkgs = remember(menuFor, dataVersion, showAll) { Store.whitelist() }
        val filteredApps = remember(allApps, search, appsFilter, pinnedPkgs, whitelistPkgs, pickingAppsForHome) {
            allApps.filter { (pkg, label) ->
                val matchesSearch = search.isBlank() || label.contains(search, ignoreCase = true)
                val matchesFilter = when {
                    appsFilter == "pinned" -> pkg in pinnedPkgs
                    !pickingAppsForHome && appsFilter == "focus" -> pkg in whitelistPkgs
                    else -> true
                }
                matchesSearch && matchesFilter
            }
        }
        Column(Modifier.fillMaxSize().background(LifePalette.Bg).windowInsetsPadding(WindowInsets.systemBars).imePadding().padding(Space.lg)) {
            Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Label(if (pickingAppsForHome) "Ajouter à l'accueil (${pinnedPkgs.size})" else "Apps (${filteredApps.size})", color = Bw.White)
                Text(
                    if (pickingAppsForHome) "✓ TERMINER" else "FERMER",
                    color = if (pickingAppsForHome) Bw.Black else Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    modifier = Modifier.then(if (pickingAppsForHome) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                        .clickable { showAll = false; pickingAppsForHome = false; appsFilter = "all" }.padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
            OutlinedTextField(
                value = search, onValueChange = { search = it },
                label = { Text("CHERCHER UNE APP", fontSize = 10.sp, letterSpacing = 2.sp) }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = if (pickingAppsForHome) ImeAction.Done else ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (!pickingAppsForHome && filteredApps.isNotEmpty()) { launch(filteredApps.first().first); showAll = false } }),
                modifier = Modifier.fillMaxWidth(), colors = bwFieldColors(), textStyle = TextStyle(fontSize = 15.sp)
            )
            Spacer(Modifier.height(Space.sm))
            LazyColumn(Modifier.weight(1f)) {
                items(filteredApps, key = { it.first }) { (pkg, label) ->
                    val isPinned = pkg in pinnedPkgs
                    Row(Modifier.fillMaxWidth().combinedClickable(
                        onClick = { if (pickingAppsForHome) { if (isPinned) unpin(pkg) else pinApp(pkg) } else { launch(pkg); showAll = false } },
                        onLongClick = { menuFor = pkg }
                    ).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label.lowercase(), color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (pickingAppsForHome) {
                            Text(if (isPinned) "✓ ACCUEIL" else "+ ÉPINGLER", color = if (isPinned) Bw.Black else Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                                modifier = Modifier.then(if (isPinned) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3)).padding(horizontal = 8.dp, vertical = 4.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.sm))
            BwButton(if (pickingAppsForHome) "✓ Terminer" else "Fermer", ghost = !pickingAppsForHome) { showAll = false; pickingAppsForHome = false; appsFilter = "all" }
        }
    }

    menuFor?.let { pkg ->
        val shortcuts = remember(pkg) { shortcutsOf(ctx, pkg) }
        val system = remember(pkg) { isSystemApp(ctx, pkg) }
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        LaunchedEffect(pkg) { focus.clearFocus(force = true) }
        LifeBottomSheet(onDismiss = { menuFor = null }) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text((labelOf[pkg] ?: pkg).uppercase(), color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp)
                Text(pkg, color = Bw.G4, fontSize = 11.sp)
                Spacer(Modifier.height(Space.md))
                val inWhitelist = pkg in Store.whitelist()
                BwButton(if (inWhitelist) "Autorisée en focus — retirer" else "Autoriser pendant le focus", ghost = true) {
                    Store.toggleWhitelist(pkg); Flash.show(if (inWhitelist) "Bloquée pendant le focus" else "Autorisée pendant le focus"); menuFor = null
                }
                Spacer(Modifier.height(10.dp))
                val isPinned = Store.grid().any { it.optString("type") == "app" && it.optString("pkg") == pkg }
                if (!isPinned) BwButton("Épingler à l'accueil", ghost = true) { pinApp(pkg); menuFor = null }
                else {
                    BwButton("Organiser sur l'accueil", ghost = true) { isEditMode = true; selectedKey = "app_$pkg"; menuFor = null }
                    Spacer(Modifier.height(10.dp))
                    BwButton("Retirer de l'accueil", ghost = true) { unpin(pkg); menuFor = null }
                }
                Spacer(Modifier.height(10.dp))
                BwButton("Mettre dans un dossier", ghost = true) { pickFolderFor = pkg; menuFor = null }
                if (shortcuts.isNotEmpty()) { Spacer(Modifier.height(10.dp)); BwButton("Raccourcis · ${shortcuts.size}", ghost = true) { shortcutsFor = pkg; menuFor = null } }
                Spacer(Modifier.height(10.dp))
                BwButton("Widgets de cette app", ghost = true) { widgetPkg = pkg; showAnkiPicker = true; menuFor = null }
                Spacer(Modifier.height(10.dp))
                BwButton("Infos de l'app", ghost = true) { appInfo(ctx, pkg); menuFor = null }
                Spacer(Modifier.height(10.dp))
                BwButton("Voir dans le store", ghost = true) { openStore(ctx, pkg); menuFor = null }
                if (!system) { Spacer(Modifier.height(10.dp)); BwButton("Désinstaller") { uninstallApp(ctx, pkg); menuFor = null } }
                Spacer(Modifier.height(Space.md))
                BwButton("Annuler", ghost = true) { menuFor = null }
            }
        }
    }

    shortcutsFor?.let { pkg ->
        val shortcuts = remember(pkg) { shortcutsOf(ctx, pkg) }
        LifeBottomSheet(onDismiss = { shortcutsFor = null }) {
            Label("Raccourcis — ${(labelOf[pkg] ?: pkg).lowercase()}", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            shortcuts.forEach { s ->
                Text(shortcutLabel(s).lowercase(), color = Bw.White, fontSize = 17.sp,
                    modifier = Modifier.fillMaxWidth().clickable { startShortcut(ctx, s); shortcutsFor = null }.padding(vertical = 10.dp))
            }
            BwButton("Fermer", ghost = true) { shortcutsFor = null }
        }
    }

    pickFolderFor?.let { pkg ->
        LifeBottomSheet(onDismiss = { pickFolderFor = null }) {
            Label("Dans quel dossier ?")
            Spacer(Modifier.height(Space.md))
            folderNames.forEach { name -> BwButton(name, ghost = true) { addToFolder(pkg, name); pickFolderFor = null }; Spacer(Modifier.height(Space.sm)) }
            OutlinedTextField(value = newFolderName, onValueChange = { newFolderName = it }, label = { Text("NOUVEAU DOSSIER", fontSize = 10.sp, letterSpacing = 2.sp) }, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors())
            Spacer(Modifier.height(10.dp))
            BwButton("Créer et ajouter", enabled = newFolderName.isNotBlank()) { addToFolder(pkg, newFolderName.trim()); newFolderName = ""; pickFolderFor = null }
        }
    }

    folderMenuFor?.let { name ->
        LifeBottomSheet(onDismiss = { folderMenuFor = null }) {
            Text(name.uppercase(), color = Bw.White, fontSize = 22.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            Spacer(Modifier.height(Space.md))
            BwButton("Ouvrir") { openFolder = name; folderMenuFor = null }; Spacer(Modifier.height(10.dp))
            BwButton("Ajouter des apps", ghost = true) { folderAddApps = name; folderAppSearch = ""; folderMenuFor = null }; Spacer(Modifier.height(10.dp))
            BwButton("Renommer", ghost = true) { renamingFolder = name; renameFolderInput = name; folderMenuFor = null }; Spacer(Modifier.height(10.dp))
            BwButton("Organiser sur l'accueil", ghost = true) { isEditMode = true; selectedKey = "folder_$name"; folderMenuFor = null }; Spacer(Modifier.height(10.dp))
            BwButton("Supprimer ce dossier", ghost = true) { removeFolder(name); folderMenuFor = null }
        }
    }

    renamingFolder?.let { oldName ->
        LifeBottomSheet(onDismiss = { renamingFolder = null }) {
            Label("Renommer le dossier", color = Bw.White)
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(value = renameFolderInput, onValueChange = { renameFolderInput = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors())
            Spacer(Modifier.height(Space.md))
            BwButton("Enregistrer", enabled = renameFolderInput.isNotBlank()) { renameFolder(oldName, renameFolderInput); renamingFolder = null; renameFolderInput = "" }
        }
    }

    openFolder?.let { name ->
        val gridVerF = layoutVersion + act.widgetsVersion.intValue
        val list = remember(gridVerF) { Store.grid() }
        val folder = list.find { it.optString("type") == "folder" && it.optString("name") == name }
        val apps = folder?.optJSONArray("apps") ?: JSONArray()
        LifeBottomSheet(onDismiss = { openFolder = null }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(name.uppercase(), color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                Text("RENOMMER", color = Bw.G5, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.border(1.dp, Bw.G3).clickable { renamingFolder = name; renameFolderInput = name }.padding(horizontal = 8.dp, vertical = 5.dp))
            }
            Spacer(Modifier.height(12.dp))
            repeat(apps.length()) { idx ->
                val pkg = apps.getString(idx)
                Row(Modifier.fillMaxWidth().combinedClickable(onClick = { launch(pkg); openFolder = null }, onLongClick = { menuFor = pkg }).padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text((labelOf[pkg] ?: pkg).lowercase(), color = Bw.White, fontSize = 17.sp)
                    Text("RETIRER", color = Bw.G4, fontSize = 9.sp, modifier = Modifier.clickable {
                        val kept = JSONArray()
                        for (j in 0 until apps.length()) if (j != idx) kept.put(apps.getString(j))
                        if (folder != null) folder.put("apps", kept); Store.saveGrid(list); layoutVersion++
                    })
                }
            }
            Spacer(Modifier.height(10.dp))
            BwButton("+ Ajouter des apps") { folderAddApps = name; folderAppSearch = "" }
        }
    }

    folderAddApps?.let { folderName ->
        val gridVerFA = layoutVersion + act.widgetsVersion.intValue
        val inFolderPkgs = remember(gridVerFA, folderName) {
            val arr = Store.grid().find { it.optString("type") == "folder" && it.optString("name") == folderName }?.optJSONArray("apps") ?: JSONArray()
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }
        val filtered = remember(allApps, folderAppSearch) { allApps.filter { folderAppSearch.isBlank() || it.second.contains(folderAppSearch, ignoreCase = true) } }
        Column(Modifier.fillMaxSize().background(LifePalette.Bg).windowInsetsPadding(WindowInsets.systemBars).imePadding().padding(Space.lg)) {
            Label("Dossier ${folderName.uppercase()} — choisir les apps", color = Bw.White)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(value = folderAppSearch, onValueChange = { folderAppSearch = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors())
            LazyColumn(Modifier.weight(1f)) {
                items(filtered, key = { it.first }) { (pkg, label) ->
                    val inside = pkg in inFolderPkgs
                    Row(Modifier.fillMaxWidth().clickable { toggleAppInFolder(pkg, folderName) }.padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(label.lowercase(), color = if (inside) Bw.White else Bw.G5, fontSize = 17.sp)
                        Text(if (inside) "✓ DANS DOSSIER" else "+ AJOUTER", color = if (inside) Bw.Black else Bw.G4, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            BwButton("✓ Terminer") { folderAddApps = null; folderAppSearch = "" }
        }
    }

    if (showNewFolderDialog) {
        LifeBottomSheet(onDismiss = { showNewFolderDialog = false }) {
            Text("CRÉER UN DOSSIER", color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
            Spacer(Modifier.height(Space.md))
            OutlinedTextField(value = newFolderNameInput, onValueChange = { newFolderNameInput = it }, singleLine = true, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors())
            Spacer(Modifier.height(Space.md))
            BwButton("Créer", enabled = newFolderNameInput.isNotBlank()) {
                val name = newFolderNameInput.trim()
                val list = Store.grid().toMutableList()
                if (list.none { it.optString("type") == "folder" && it.optString("name") == name }) {
                    val (c, r) = act.findFreeSlot(list, 2, 1)
                    list.add(JSONObject().put("type", "folder").put("name", name).put("apps", JSONArray()).put("c", c).put("r", r).put("w", 2).put("h", 1))
                    Store.saveGrid(list); layoutVersion++; Flash.show("Dossier créé")
                }
                newFolderNameInput = ""; showNewFolderDialog = false
            }
        }
    }

    if (!onboarded && section == null) {
        TourOverlay(
            state = tourState,
            onOpenPlan = { Store.setOnboarded(); onboarded = true; goPlanAfterOnb = true },
            onFinish = { Store.setOnboarded(); onboarded = true },
            onDataChanged = { dataVersion++; pushAsync() }
        )
    }

    if (askDelete) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        LifeBottomSheet(onDismiss = { askDelete = false; deleteWord = "" }) {
            Label("Supprimer mon compte", color = Bw.White)
            Spacer(Modifier.height(12.dp))
            Text("Écris SUPPRIMER pour confirmer.", color = Bw.G4, fontSize = 12.sp)
            Spacer(Modifier.height(Space.sm))
            OutlinedTextField(value = deleteWord, onValueChange = { deleteWord = it }, modifier = Modifier.fillMaxWidth(), colors = bwFieldColors())
            Spacer(Modifier.height(Space.md))
            BwButton(if (deleting) "Suppression…" else "Supprimer définitivement", enabled = deleteWord.trim().uppercase() == "SUPPRIMER" && !deleting) {
                deleting = true
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { deleteOwnAccount() }
                    deleting = false
                    if (ok) { Store.clearSession(); askDelete = false; deleteWord = ""; Flash.show("Compte supprimé"); section = null }
                    else Flash.show("Échec de la suppression")
                }
            }
        }
    }

    FlashHost()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BlockContent(
    item: JSONObject, isEditMode: Boolean, onLaunch: (String) -> Unit, onOpenFolder: (String) -> Unit,
    onLongClick: () -> Unit, widgetHost: android.appwidget.AppWidgetHost, awm: android.appwidget.AppWidgetManager,
    labelOf: Map<String, String>, whitelist: Set<String>
) {
    val w = item.optInt("w", 1); val h = item.optInt("h", 1)
    when (item.optString("type")) {
        "app" -> {
            val pkg = item.optString("pkg"); val label = (labelOf[pkg] ?: pkg).lowercase(); val isFocusOk = pkg in whitelist
            Box(Modifier.fillMaxSize().combinedClickable(enabled = !isEditMode, onClick = { onLaunch(pkg) }, onLongClick = onLongClick).padding(horizontal = 9.dp, vertical = 7.dp),
                contentAlignment = if (w == 1 && h == 1) Alignment.Center else Alignment.CenterStart) {
                Text(label, color = Bw.White, fontSize = when { w == 1 && h == 1 -> 11.sp; w == 2 && h == 1 -> 14.sp; w >= 3 && h == 1 -> 18.sp; else -> 16.sp },
                    fontWeight = FontWeight.SemiBold, maxLines = if (h == 1) (if (w == 1) 2 else 1) else 3, overflow = TextOverflow.Ellipsis)
                if (isFocusOk && !isEditMode) Text("•", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Black, modifier = Modifier.align(Alignment.TopEnd))
            }
        }
        "folder" -> {
            val name = item.optString("name"); val apps = item.optJSONArray("apps") ?: JSONArray()
            Column(Modifier.fillMaxSize().combinedClickable(enabled = !isEditMode, onClick = { onOpenFolder(name) }, onLongClick = onLongClick).padding(horizontal = 9.dp, vertical = 7.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Text("▾ " + name.lowercase(), color = Bw.White, fontSize = if (w >= 3) 17.sp else 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (apps.length() == 0) "vide" else "${apps.length()} app${if (apps.length() > 1) "s" else ""}", color = Bw.G4, fontSize = 10.sp)
            }
        }
        "widget" -> {
            val id = item.optInt("id"); val info = awm.getAppWidgetInfo(id)
            if (info != null) {
                AndroidView(factory = { c -> widgetHost.createView(c.applicationContext, id, info) },
                    update = { view -> runCatching { view.updateAppWidgetSize(Bundle(), w * 90, h * 74, w * 90, h * 74) } },
                    modifier = Modifier.fillMaxSize())
            }
        }
    }
}

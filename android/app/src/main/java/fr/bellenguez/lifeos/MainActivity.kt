package fr.bellenguez.lifeos

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContent {
            LifeOSTheme(useDynamicAccent = true) {
                Root()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Store.focusActive()) {
            startActivity(Intent(this, BlockerActivity::class.java))
        }
    }
}

/* ===== Permissions nécessaires au verrouillage ===== */
fun hasUsageAccess(ctx: Context): Boolean {
    val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
    val mode = ops.unsafeCheckOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
    )
    return mode == AppOpsManager.MODE_ALLOWED
}

fun canOverlay(ctx: Context): Boolean = Settings.canDrawOverlays(ctx)

private enum class Tab(val title: String) {
    NOW("Now"), PLAN("Plan"), WHY("Pourquoi"), APPS("Apps"), STREAK("Streak")
}

@Composable
fun Root() {
    var logged by remember { mutableStateOf(!Supa.configured() || Store.session() != null) }
    if (logged) App() else AuthScreen(onLogged = { logged = true })
}

@Composable
fun App() {
    var tab by remember { mutableStateOf(Tab.NOW) }
    var refresh by remember { mutableIntStateOf(0) }
    var showPerms by remember { mutableStateOf(false) }

    var lastLocalEdit by remember { mutableStateOf(0L) }
    LaunchedEffect(Unit) {
        val pulled = withContext(Dispatchers.IO) { Supa.tryPull() }
        if (pulled) refresh++
    }
    LaunchedEffect(refresh) {
        if (refresh > 0 && lastLocalEdit > 0) {
            delay(1200)
            withContext(Dispatchers.IO) { Supa.tryPush() }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(4000)
            if (System.currentTimeMillis() - lastLocalEdit > 2500) {
                val changed = withContext(Dispatchers.IO) { Supa.pollAndPull() }
                if (changed) { lastLocalEdit = 0L; refresh++ }
            }
        }
    }
    val realtimeOwner = remember { Any() }
    DisposableEffect(realtimeOwner) {
        Supa.startRealtime(realtimeOwner) { refresh++ }
        onDispose { Supa.stopRealtime(realtimeOwner) }
    }
    val markEdit: () -> Unit = { lastLocalEdit = System.currentTimeMillis(); refresh++ }

    Column(
        Modifier
            .fillMaxSize()
            .background(LifePalette.Bg)
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        Header(refresh)
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.NOW -> NowScreen(refresh, onChange = markEdit, onNeedPerms = { showPerms = true }, goPlan = { tab = Tab.PLAN })
                Tab.PLAN -> PlanScreen(onChange = markEdit)
                Tab.WHY -> WhyScreen(refresh, onChange = markEdit)
                Tab.APPS -> AppsScreen()
                Tab.STREAK -> StreakScreen(refresh, onChange = markEdit)
            }
        }
        BottomNav(tab, onSelect = { tab = it })
    }

    if (showPerms) {
        LifeBottomSheet(onDismiss = { showPerms = false }) {
            PermissionsSheet(onDone = { showPerms = false })
        }
    }
}

@Composable
private fun Header(refresh: Int) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.lg, vertical = Space.md),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("LIFEOS", color = Bw.White, fontSize = 15.sp, fontWeight = FontWeight.Black, letterSpacing = 5.sp)
        val streak = remember(refresh) { Store.streak }
        Text(
            "J$streak",
            color = Bw.G5,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.sp,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(LifePalette.Surface)
                .border(CardBorder, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
    Divider()
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LifePalette.Border))
}

/* ================= NOW ================= */
@Composable
private fun NowScreen(refresh: Int, onChange: () -> Unit, onNeedPerms: () -> Unit, goPlan: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); tick++ } }

    val cur = remember(tick, refresh) { Schedule.current() }
    val blocks = Schedule.today()
    val checks = remember(refresh) { Store.checks() }

    if (blocks.isEmpty()) {
        Column(
            Modifier.fillMaxSize().padding(Space.xl),
            verticalArrangement = Arrangement.Center
        ) {
            Label("Rien de planifié")
            Spacer(Modifier.height(12.dp))
            Text(
                "TA JOURNÉE EST VIDE.",
                color = Bw.White, fontSize = 30.sp, fontWeight = FontWeight.Black, lineHeight = 32.sp
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "C'est toi qui décides ce que tu fais. Planifie tes blocs, puis exécute.",
                color = Bw.G5, fontSize = 14.sp, lineHeight = 22.sp
            )
            Spacer(Modifier.height(Space.xl))
            BwButton("Planifier ma journée") { goPlan() }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Column(Modifier.padding(Space.lg)) {
                Spacer(Modifier.height(Space.sm))
                Label(
                    when (cur.mode) {
                        "now" -> "Maintenant"
                        "next" -> "Prochain bloc"
                        else -> "Journée terminée"
                    }
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    if (cur.idx >= 0) blocks[cur.idx].name.uppercase() else "REPOS.",
                    color = Bw.White,
                    fontSize = 32.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 34.sp
                )
                if (cur.idx >= 0) {
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        "${blocks[cur.idx].time}  ·  ${blocks[cur.idx].hat.uppercase()}",
                        color = Bw.G5, fontSize = 12.sp, letterSpacing = 2.sp
                    )
                }
                Spacer(Modifier.height(Space.xl))
                BwButton("Entrer en focus", enabled = cur.idx >= 0) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    if (!hasUsageAccess(ctx) || !canOverlay(ctx)) {
                        onNeedPerms()
                    } else {
                        Store.startFocus(blocks[cur.idx].id)
                        ctx.startForegroundService(Intent(ctx, FocusService::class.java))
                        ctx.startActivity(Intent(ctx, BlockerActivity::class.java))
                    }
                }
            }
            Divider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Label("Aujourd'hui")
                val doneCount = blocks.count { it.id in checks }
                val pct = if (blocks.isEmpty()) 0 else 100 * doneCount / blocks.size
                Label("$pct %", color = Bw.G5)
            }
            ProgressLine(blocks.count { it.id in checks }.toFloat() / blocks.size.coerceAtLeast(1))
        }
        itemsIndexed(blocks) { i, b ->
            val done = b.id in checks
            val isCurrent = cur.mode == "now" && cur.idx == i
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(if (isCurrent) LifePalette.Surface else LifePalette.Bg)
                    .clickable {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        Store.setCheck(b.id, !done)
                        onChange()
                    }
                    .padding(horizontal = Space.lg, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (done) Modifier.background(Bw.White)
                            else Modifier.border(1.dp, Bw.G4, RoundedCornerShape(6.dp))
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (done) Text("✕", color = Bw.Black, fontSize = 12.sp, fontWeight = FontWeight.Black)
                }
                Spacer(Modifier.width(14.dp))
                Text(b.time, color = Bw.G4, fontSize = 11.sp, modifier = Modifier.width(76.dp))
                Text(
                    b.name.uppercase(),
                    color = if (done) Bw.G4 else Bw.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    modifier = Modifier.weight(1f)
                )
                if (b.nn) {
                    Text(
                        "NN", color = Bw.White, fontSize = 9.sp, fontWeight = FontWeight.Bold,
                        letterSpacing = 2.sp,
                        modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 4.dp, vertical = 1.dp)
                    )
                }
            }
            Divider()
        }
    }
}

@Composable
private fun ProgressLine(fraction: Float) {
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.lg).height(3.dp).background(LifePalette.SurfaceHi)) {
        Box(
            Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .height(3.dp)
                .background(androidx.compose.material3.MaterialTheme.colorScheme.primary)
        )
    }
}

/* ================= PLAN ================= */
private const val DAY_TODAY = "today"
private const val DAY_TOMORROW = "tomorrow"
private val DAY_TABS = listOf(
    DAY_TODAY to "AUJ.",
    DAY_TOMORROW to "DEMAIN",
    Schedule.DAY_WEEKDAY to "LUN–VEN",
    Schedule.DAY_SATURDAY to "SAM",
    Schedule.DAY_SUNDAY to "DIM"
)

@Composable
fun PlanScreen(onChange: () -> Unit) {
    var day by remember { mutableStateOf(DAY_TOMORROW) }
    var blocks by remember(day) {
        mutableStateOf(
            when (day) {
                DAY_TODAY -> Schedule.today()
                DAY_TOMORROW -> Schedule.dayPlan(Store.dateKey(1))
                else -> Schedule.blocksFor(day)
            }
        )
    }
    var goals by remember { mutableStateOf(Schedule.goals) }

    fun saveBlocks(list: List<Block>) {
        blocks = list
        when (day) {
            DAY_TODAY -> Schedule.saveDayPlan(Store.dateKey(0), list)
            DAY_TOMORROW -> Schedule.saveDayPlan(Store.dateKey(1), list)
            else -> Schedule.saveBlocks(day, list)
        }
        onChange()
    }

    fun saveGoals(list: List<Goal>) {
        goals = list
        Schedule.saveGoals(list)
        onChange()
    }

    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Label("Plan — tes blocs, tes règles", modifier = Modifier.padding(Space.lg))
            Row(Modifier.padding(horizontal = Space.lg), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DAY_TABS.forEach { (key, label) ->
                    val active = day == key
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .then(
                                if (active) Modifier.background(Bw.White)
                                else Modifier.background(LifePalette.Surface).border(CardBorder, RoundedCornerShape(10.dp))
                            )
                            .clickable { day = key }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            label, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                            color = if (active) Bw.Black else Bw.G5
                        )
                    }
                }
            }
            if (day == DAY_TODAY) {
                Text(
                    "Tu réorganises la journée en cours. Un bloc NN ne peut pas être retiré ni dégradé.",
                    color = Bw.G4, fontSize = 12.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp)
                )
            }
            if (day == DAY_TOMORROW) {
                Text(
                    "Routine du soir : planifie demain (${Store.dateKey(1)}). À minuit, ce plan devient ta journée — il prime sur le plan type.",
                    color = Bw.G4, fontSize = 12.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = 10.dp)
                )
                if (blocks.isEmpty()) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Space.lg)
                            .clip(RoundedCornerShape(14.dp))
                            .background(LifePalette.Surface)
                            .border(CardBorder, RoundedCornerShape(14.dp))
                            .clickable { saveBlocks(Schedule.blocksFor(Schedule.dayNameFor(1))) }
                            .padding(vertical = 12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "PARTIR DU PLAN TYPE DE DEMAIN",
                            color = Bw.G5, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp
                        )
                    }
                }
            }
            Spacer(Modifier.height(Space.sm))
        }
        itemsIndexed(blocks) { i, b ->
            Column(
                Modifier
                    .padding(horizontal = Space.lg, vertical = 6.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(LifePalette.Surface)
                    .border(CardBorder, RoundedCornerShape(16.dp))
                    .padding(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    OutlinedTextField(
                        value = b.time,
                        onValueChange = { saveBlocks(blocks.toMutableList().also { l -> l[i] = b.copy(time = it) }) },
                        label = { Text("HEURES", fontSize = 9.sp, letterSpacing = 2.sp) },
                        modifier = Modifier.width(140.dp), colors = bwFieldColors(),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                    )
                    OutlinedTextField(
                        value = b.name,
                        onValueChange = { saveBlocks(blocks.toMutableList().also { l -> l[i] = b.copy(name = it) }) },
                        label = { Text("BLOC", fontSize = 9.sp, letterSpacing = 2.sp) },
                        modifier = Modifier.weight(1f), colors = bwFieldColors(),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                    )
                }
                Spacer(Modifier.height(Space.sm))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                    OutlinedTextField(
                        value = b.hat,
                        onValueChange = { saveBlocks(blocks.toMutableList().also { l -> l[i] = b.copy(hat = it) }) },
                        label = { Text("CASQUETTE", fontSize = 9.sp, letterSpacing = 2.sp) },
                        modifier = Modifier.weight(1f), colors = bwFieldColors(),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                    )
                    val nnLocked = day == DAY_TODAY && b.nn
                    Text(
                        "NN", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                        color = if (b.nn) Bw.Black else Bw.G4,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .then(
                                if (b.nn) Modifier.background(Bw.White)
                                else Modifier.background(LifePalette.SurfaceHi).border(CardBorder, RoundedCornerShape(8.dp))
                            )
                            .clickable(enabled = !nnLocked) {
                                saveBlocks(blocks.toMutableList().also { l -> l[i] = b.copy(nn = !b.nn) })
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                    if (!nnLocked) {
                        Text(
                            "✕", fontSize = 13.sp, color = Bw.G4,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(LifePalette.SurfaceHi)
                                .border(CardBorder, RoundedCornerShape(8.dp))
                                .clickable { saveBlocks(blocks.toMutableList().also { l -> l.removeAt(i) }) }
                                .padding(horizontal = 11.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }
        item {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(LifePalette.Surface)
                    .border(CardBorder, RoundedCornerShape(14.dp))
                    .clickable { saveBlocks(blocks + Block("09h00–10h00", "", "perso")) }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("+ BLOC", color = Bw.G5, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            Divider()
            Label("Quotas de la semaine", modifier = Modifier.padding(Space.lg))
        }
        itemsIndexed(goals) { i, g ->
            Row(
                Modifier.padding(horizontal = Space.lg, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = g.name,
                    onValueChange = { saveGoals(goals.toMutableList().also { l -> l[i] = g.copy(name = it) }) },
                    label = { Text("OBJECTIF", fontSize = 9.sp, letterSpacing = 2.sp) },
                    modifier = Modifier.weight(1f), colors = bwFieldColors(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                )
                OutlinedTextField(
                    value = if (g.quota == 0) "" else g.quota.toString(),
                    onValueChange = { v ->
                        saveGoals(goals.toMutableList().also { l -> l[i] = g.copy(quota = v.toIntOrNull() ?: 0) })
                    },
                    label = { Text("QUOTA", fontSize = 9.sp, letterSpacing = 2.sp) },
                    modifier = Modifier.width(80.dp), colors = bwFieldColors(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                )
                OutlinedTextField(
                    value = g.unit,
                    onValueChange = { saveGoals(goals.toMutableList().also { l -> l[i] = g.copy(unit = it) }) },
                    label = { Text("UNITÉ", fontSize = 9.sp, letterSpacing = 2.sp) },
                    modifier = Modifier.width(90.dp), colors = bwFieldColors(),
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp)
                )
                Text(
                    "✕", fontSize = 13.sp, color = Bw.G4,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(LifePalette.Surface)
                        .border(CardBorder, RoundedCornerShape(8.dp))
                        .clickable { saveGoals(goals.toMutableList().also { l -> l.removeAt(i) }) }
                        .padding(horizontal = 10.dp, vertical = 7.dp)
                )
            }
        }
        item {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = 10.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(LifePalette.Surface)
                    .border(CardBorder, RoundedCornerShape(14.dp))
                    .clickable { saveGoals(goals + Goal("", 1, "x")) }
                    .padding(vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("+ OBJECTIF", color = Bw.G5, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 3.sp)
            }
            Spacer(Modifier.height(30.dp))
        }
    }
}

/* ================= POURQUOI ================= */
@Composable
fun WhyScreen(refresh: Int, onChange: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var addingText by remember { mutableStateOf(false) }
    val items = remember(refresh) { Store.whyItems() }

    val pickMedia = { type: String ->
        { uri: Uri? ->
            if (uri != null) {
                ctx.contentResolver.takePersistableUriPermission(
                    uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
                Store.addWhy(JSONObject().put("type", type).put("uri", uri.toString()))
                onChange()
            }
        }
    }
    val imgLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(), pickMedia("img")
    )
    val vidLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(), pickMedia("vid")
    )

    Column(Modifier.fillMaxSize()) {
        Label("Pourquoi — arsenal de motivation", modifier = Modifier.padding(Space.lg))
        LazyColumn(Modifier.weight(1f)) {
            if (items.isEmpty()) {
                item {
                    Text(
                        "Vide. Ajoute ce qui te rappelle pourquoi tu te lèves à 6h15.\nTon futur toi en focus le verra.",
                        color = Bw.G4, fontSize = 13.sp, lineHeight = 22.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(34.dp)
                    )
                }
            }
            itemsIndexed(items) { i, it ->
                WhyItemView(it, onDelete = { Store.removeWhy(i); onChange() })
            }
        }
        if (addingText) {
            LifeBottomSheet(onDismiss = { addingText = false }) {
                var text by remember { mutableStateOf("") }
                Label("Nouveau texte", color = Bw.White)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    modifier = Modifier.fillMaxWidth(),
                    colors = bwFieldColors()
                )
                Spacer(Modifier.height(12.dp))
                BwButton("Ajouter", enabled = text.isNotBlank()) {
                    Store.addWhy(JSONObject().put("type", "txt").put("text", text.trim()))
                    addingText = false
                    onChange()
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(Space.sm)
        ) {
            SmallGhost("+ TEXTE", Modifier.weight(1f)) { addingText = true }
            SmallGhost("+ IMAGE", Modifier.weight(1f)) { imgLauncher.launch(arrayOf("image/*")) }
            SmallGhost("+ VIDÉO", Modifier.weight(1f)) { vidLauncher.launch(arrayOf("video/*")) }
        }
    }
}

@Composable
private fun SmallGhost(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(LifePalette.Surface)
            .border(CardBorder, RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = Bw.G5, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
    }
}

/* ================= STREAK ================= */
@Composable
fun StreakScreen(refresh: Int, onChange: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    val checks = remember(refresh) { Store.checks() }
    val blocks = Schedule.today()
    val hasNn = blocks.any { it.nn }
    val nnOk = hasNn && blocks.filter { it.nn }.all { it.id in checks }
    val isClosed = remember(refresh) { Store.isDayClosed() }
    val cutoff = remember(refresh) { Store.sleepCutoff() }

    Column(Modifier.fillMaxSize().padding(Space.lg), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(Space.md))
        LifeCard(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "${Store.streak}", color = Bw.White,
                    fontSize = 86.sp, fontWeight = FontWeight.Black
                )
                Label("Jours complets consécutifs", color = Bw.G5)
            }
        }

        Spacer(Modifier.height(18.dp))

        LifeCard(modifier = Modifier.fillMaxWidth()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "HEURE LIMITE SOMMEIL · $cutoff",
                    color = Bw.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf("22:00", "22:15", "22:30", "22:45", "23:00").forEach { timeOption ->
                        val selected = (timeOption == cutoff)
                        Text(
                            timeOption,
                            color = if (selected) Bw.Black else Bw.G5,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .then(
                                    if (selected) Modifier.background(Bw.White, RoundedCornerShape(50))
                                    else Modifier.background(LifePalette.SurfaceHi, RoundedCornerShape(50))
                                )
                                .clickable {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    Store.setSleepCutoff(timeOption)
                                    onChange()
                                }
                                .padding(vertical = 9.dp)
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(Space.lg))

        BwButton(
            when {
                isClosed -> "Journée fermée · Sommeil"
                !hasNn -> "Aucun NN planifié"
                nnOk -> "CLOSE THE DAY"
                else -> "Blocs NN incomplets"
            },
            enabled = (isClosed || nnOk) && hasNn
        ) {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            if (isClosed) {
                ctx.startActivity(Intent(ctx, SleepActivity::class.java))
            } else {
                val onTime = Store.closeDay()
                InstallGuard.disableTetheringAndNetwork(ctx)
                SleepManager.scheduleUnlock(ctx)
                if (onTime) {
                    Flash.show("Journée fermée à l'heure ! Streak +1")
                } else {
                    Flash.show("Fermée après $cutoff : Streak remis à zéro")
                }
                onChange()
                ctx.startActivity(Intent(ctx, SleepActivity::class.java))
            }
        }

        Spacer(Modifier.height(18.dp))

        LifeCard(modifier = Modifier.fillMaxWidth()) {
            Text(
                "• CLOSE THE DAY : validable dès que tous les blocs NN sont terminés.\n" +
                    "• Heure limite : streak +1 avant $cutoff. Après $cutoff : streak à zéro.\n" +
                    "• Sommeil immédiat : apps bloquées jusqu'à 05:00.\n" +
                    "• Réveil préservé : l'alarme du matin sonne normalement.",
                color = Bw.G5, fontSize = 12.sp, lineHeight = 20.sp
            )
        }
    }
}

/* ================= PERMISSIONS ================= */
@Composable
fun PermissionsSheet(onDone: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxWidth()) {
        Text(
            "AUTORISATIONS DE VERROUILLAGE",
            color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp
        )
        Spacer(Modifier.height(Space.md))
        Text(
            "Pour bloquer le téléphone, LifeOS doit :\n\n" +
                "1. Voir quelle app est au premier plan (accès aux données d'utilisation)\n" +
                "2. S'afficher par-dessus les autres apps",
            color = Bw.G5, fontSize = 14.sp, lineHeight = 23.sp
        )
        Spacer(Modifier.height(Space.xl))
        BwButton(
            if (hasUsageAccess(ctx)) "1. Accès utilisation — OK" else "1. Accès utilisation",
            ghost = hasUsageAccess(ctx)
        ) {
            ctx.startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        Spacer(Modifier.height(12.dp))
        BwButton(
            if (canOverlay(ctx)) "2. Superposition — OK" else "2. Superposition",
            ghost = canOverlay(ctx)
        ) {
            ctx.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${ctx.packageName}")
                )
            )
        }
        Spacer(Modifier.height(Space.lg))
        var notif by remember { mutableStateOf(Notifs.enabled()) }
        BwButton(
            if (notif) "Rappels de bloc — activés" else "Rappels de bloc — coupés",
            ghost = notif
        ) {
            notif = !notif
            Notifs.setEnabled(notif)
            Notifs.schedule(ctx)
        }
        Text(
            "Une notif au début de chaque bloc, avec un bouton pour entrer en focus.",
            color = Bw.G4, fontSize = 11.sp, lineHeight = 17.sp,
            modifier = Modifier.padding(top = Space.sm)
        )
        Spacer(Modifier.height(Space.lg))
        BwButton("Fermer", ghost = true) { onDone() }
    }
}

/* ================= AUTH ================= */
@Composable
fun AuthScreen(onLogged: () -> Unit) {
    var email by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun submit(signup: Boolean) {
        busy = true; error = null; notice = null
        scope.launch {
            try {
                val session = withContext(Dispatchers.IO) {
                    if (signup) Supa.signUp(email.trim(), pass) else Supa.signIn(email.trim(), pass)
                }
                if (session == null) {
                    error = "Compte créé — confirme ton email puis connecte-toi."
                } else {
                    Store.saveSession(session)
                    withContext(Dispatchers.IO) { Supa.adoptRemote() }
                    onLogged()
                }
            } catch (e: Exception) {
                error = e.message ?: "Erreur réseau"
            } finally {
                busy = false
            }
        }
    }

    fun forgot() {
        if (email.isBlank()) { error = "Entre ton email d'abord."; return }
        busy = true; error = null; notice = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { Supa.recover(email.trim()) }
                notice = "Email envoyé à ${email.trim()}. Ouvre le lien pour choisir un nouveau " +
                    "mot de passe, puis reviens te connecter ici."
            } catch (e: Exception) {
                error = e.message ?: "Erreur réseau"
            } finally {
                busy = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(LifePalette.Bg)
            .windowInsetsPadding(WindowInsets.systemBars)
            .padding(Space.xl),
        verticalArrangement = Arrangement.Center
    ) {
        Text("LIFEOS", color = Bw.White, fontSize = 26.sp, fontWeight = FontWeight.Black, letterSpacing = 8.sp)
        Spacer(Modifier.height(6.dp))
        Label("Ton système. Partout.")
        Spacer(Modifier.height(30.dp))
        val fieldColors = bwFieldColors()
        OutlinedTextField(
            value = email, onValueChange = { email = it },
            label = { Text("EMAIL", fontSize = 10.sp, letterSpacing = 2.sp) },
            modifier = Modifier.fillMaxWidth(), colors = fieldColors
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = pass, onValueChange = { pass = it },
            label = { Text("MOT DE PASSE", fontSize = 10.sp, letterSpacing = 2.sp) },
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), colors = fieldColors
        )
        if (error != null) {
            Spacer(Modifier.height(12.dp))
            Text(error!!, color = Bw.G5, fontSize = 12.sp, lineHeight = 18.sp)
        }
        if (notice != null) {
            Spacer(Modifier.height(12.dp))
            Text(notice!!, color = Bw.White, fontSize = 12.sp, lineHeight = 18.sp)
        }
        Spacer(Modifier.height(22.dp))
        BwButton(if (busy) "…" else "Se connecter", enabled = !busy && email.isNotBlank() && pass.length >= 6) {
            submit(signup = false)
        }
        Spacer(Modifier.height(10.dp))
        BwButton("Créer un compte", ghost = true, enabled = !busy && email.isNotBlank() && pass.length >= 6) {
            submit(signup = true)
        }
        Spacer(Modifier.height(Space.md))
        Text(
            "Mot de passe oublié ?",
            color = Bw.G5, fontSize = 12.sp, textAlign = TextAlign.Center,
            textDecoration = TextDecoration.Underline,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !busy) { forgot() }
                .padding(vertical = 6.dp)
        )
    }
}

/* ================= APPS ================= */
@Composable
fun AppsScreen() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalHapticFeedback.current
    var refresh by remember { mutableIntStateOf(0) }
    val apps = remember {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .distinctBy { it.first }
            .filter { it.first != ctx.packageName }
            .sortedBy { it.second.lowercase() }
    }
    val whitelist = remember(refresh) { Store.whitelist() }

    Column(Modifier.fillMaxSize()) {
        Label("Apps autorisées pendant le focus", modifier = Modifier.padding(Space.lg))
        Text(
            "Coche ce qui doit rester accessible même verrouillé. Chaque coche est une porte de sortie — choisis peu.",
            color = Bw.G4, fontSize = 12.sp, lineHeight = 19.sp,
            modifier = Modifier.padding(horizontal = Space.lg)
        )
        Spacer(Modifier.height(12.dp))
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(apps) { _, (pkg, label) ->
                val allowed = pkg in whitelist
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            Store.toggleWhitelist(pkg)
                            refresh++
                        }
                        .padding(horizontal = Space.lg, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .then(
                                if (allowed) Modifier.background(Bw.White)
                                else Modifier.border(1.dp, Bw.G4, RoundedCornerShape(6.dp))
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (allowed) Text("✕", color = Bw.Black, fontSize = 12.sp, fontWeight = FontWeight.Black)
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            label, color = if (allowed) Bw.White else Bw.G5,
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold
                        )
                        Text(pkg, color = Bw.G4, fontSize = 10.sp)
                    }
                    if (allowed) {
                        Text(
                            "LIBRE", color = Bw.White, fontSize = 9.sp,
                            fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                            modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                }
                Divider()
            }
        }
    }
}

/* ================= NAV ================= */
@Composable
private fun BottomNav(current: Tab, onSelect: (Tab) -> Unit) {
    Divider()
    Row(
        Modifier
            .fillMaxWidth()
            .background(LifePalette.Bg)
            .navigationBarsPadding()
    ) {
        Tab.entries.forEach { t ->
            Box(
                Modifier
                    .weight(1f)
                    .clickable { onSelect(t) }
                    .padding(vertical = Space.md),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    t.title.uppercase(),
                    color = if (t == current) Bw.White else Bw.G4,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp
                )
            }
        }
    }
}

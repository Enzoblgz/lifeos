package fr.bellenguez.lifeos

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * PLAN — Calendrier inspiré de Google Calendar (édition sombre OLED arrondie).
 * Modes : JOUR · 3 JOURS · MOIS.
 * - Bandeau semaine cliquable + sélecteur mensuel repliable.
 * - Frise horaire 24h avec ligne de l'heure actuelle.
 * - Tap sur un créneau vide → création immédiate à cette heure.
 * - Tap sur un événement LifeOS → fiche d'édition arrondie.
 * - Bouton flottant `+` en bas à droite.
 * - Synchronisation lecture seule avec les calendriers du téléphone (`CalSync`).
 */

private val FR_DAYS = listOf("L", "M", "M", "J", "V", "S", "D")
private val FR_DAYS_SHORT = listOf("LUN", "MAR", "MER", "JEU", "VEN", "SAM", "DIM")

private enum class CalViewMode(val label: String) {
    DAY("JOUR"),
    THREE_DAYS("3J"),
    MONTH("MOIS")
}

private data class TimelineEntry(
    val id: String,
    val startMin: Int,
    val endMin: Int,
    val title: String,
    val timeLabel: String,
    val nn: Boolean,
    val recurring: Boolean,
    val calendarLabel: String?,
    val own: JSONObject? = null
)

private data class PlacedEntry(
    val entry: TimelineEntry,
    val col: Int,
    val cols: Int
)

private fun keyOf(cal: Calendar): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

private fun calOf(key: String): Calendar = Calendar.getInstance().apply {
    try {
        time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
    } catch (_: Exception) {}
    set(Calendar.HOUR_OF_DAY, 12)
    set(Calendar.MINUTE, 0)
    set(Calendar.SECOND, 0)
    set(Calendar.MILLISECOND, 0)
}

private fun addDays(key: String, delta: Int): String =
    keyOf(calOf(key).apply { add(Calendar.DAY_OF_YEAR, delta) })

private fun mondayOf(key: String): String {
    val c = calOf(key)
    val shift = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
    c.add(Calendar.DAY_OF_YEAR, -shift)
    return keyOf(c)
}

private fun frDate(key: String): String = try {
    val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
    SimpleDateFormat("EEE d MMM", Locale.FRANCE).format(d).replace(".", "").uppercase()
} catch (_: Exception) { key }

private fun frMonthYear(cal: Calendar): String =
    SimpleDateFormat("MMMM yyyy", Locale.FRANCE).format(cal.time)
        .replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.FRANCE) else it.toString() }

private fun fmtHm(min: Int): String {
    val clamped = min.coerceIn(0, 24 * 60)
    val h = clamped / 60
    val m = clamped % 60
    return "${h}h" + String.format(Locale.FRANCE, "%02d", m)
}

private fun formatRange(startMin: Int, endMin: Int): String =
    "${fmtHm(startMin)}–${fmtHm(endMin.coerceAtLeast(startMin + 15))}"

private fun parseEventRange(timeStr: String): Pair<Int, Int>? {
    val t = timeStr.trim()
    if (t.isBlank()) return null
    val (a, z) = Schedule.parseRange(t)
    val start = a.coerceIn(0, 23 * 60 + 59)
    val hasExplicitEnd = (t.contains("–") || t.contains("-")) && z > a
    val end = if (hasExplicitEnd) z.coerceIn(start + 15, 24 * 60) else (start + 60).coerceAtMost(24 * 60)
    return start to end
}

/** Algorithme léger de placement côte-à-côte pour les événements qui se chevauchent. */
private fun layoutEntries(entries: List<TimelineEntry>): List<PlacedEntry> {
    if (entries.isEmpty()) return emptyList()
    val sorted = entries.sortedWith(compareBy({ it.startMin }, { -(it.endMin - it.startMin) }))
    val result = mutableListOf<PlacedEntry>()
    var group = mutableListOf<TimelineEntry>()
    var groupEnd = -1

    fun flushGroup() {
        if (group.isEmpty()) return
        val colEnds = mutableListOf<Int>()
        val assigned = mutableListOf<Pair<TimelineEntry, Int>>()
        for (e in group) {
            var placedCol = colEnds.indexOfFirst { it <= e.startMin }
            if (placedCol == -1) {
                placedCol = colEnds.size
                colEnds.add(e.endMin)
            } else {
                colEnds[placedCol] = e.endMin
            }
            assigned.add(e to placedCol)
        }
        val totalCols = colEnds.size.coerceAtLeast(1)
        for ((e, col) in assigned) {
            result.add(PlacedEntry(e, col, totalCols))
        }
        group = mutableListOf()
    }

    for (e in sorted) {
        if (group.isNotEmpty() && e.startMin >= groupEnd) {
            flushGroup()
            groupEnd = -1
        }
        group.add(e)
        if (e.endMin > groupEnd) groupEnd = e.endMin
    }
    flushGroup()
    return result
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PlanCalScreen(onChange: () -> Unit) {
    val ctx = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(CalViewMode.DAY) }
    var selected by remember { mutableStateOf(Store.dateKey(0)) }
    var monthCal by remember {
        mutableStateOf(calOf(Store.dateKey(0)).apply { set(Calendar.DAY_OF_MONTH, 1) })
    }
    var miniMonthOpen by remember { mutableStateOf(false) }

    // Éditeur bottom-sheet (création / édition)
    var sheetOpen by remember { mutableStateOf(false) }
    var editingEvent by remember { mutableStateOf<Long?>(null) }
    var formDate by remember { mutableStateOf(Store.dateKey(0)) }
    var newTime by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newNn by remember { mutableStateOf(false) }
    var newRec by remember { mutableStateOf("none") }
    var newRi by remember { mutableIntStateOf(1) }
    var newRd by remember { mutableStateOf(setOf<Int>()) }

    // Portée d'une modification / suppression sur un événement récurrent
    var scopeAsk by remember { mutableStateOf<Pair<Long, String>?>(null) }

    // Calendriers externes du téléphone (`CalSync`, lecture seule)
    var calVersion by remember { mutableIntStateOf(0) }
    var calGranted by remember { mutableStateOf(CalSync.granted(ctx)) }
    var calPickerOpen by remember { mutableStateOf(false) }
    val askCalendar = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok ->
        calGranted = ok
        calVersion++
        if (ok) calPickerOpen = true
    }

    val todayKey = Store.dateKey(0)
    val todayDayNum = calOf(todayKey).get(Calendar.DAY_OF_MONTH)
    val events = remember(version) { Store.events() }
    val phoneCals = remember(calGranted, calVersion) { CalSync.calendars(ctx) }
    val syncedCals = remember(calGranted, calVersion) { Store.syncedCalendars() }
    val syncedCount = phoneCals.count { it.id in syncedCals }

    val extBusy = remember(calGranted, calVersion, monthCal) {
        val first = (monthCal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        val next = (first.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
        CalSync.busyDays(ctx, keyOf(first), keyOf(next))
    }

    fun bump() {
        version++
        onChange()
    }

    fun syncMonthTo(dateKey: String) {
        val c = calOf(dateKey).apply { set(Calendar.DAY_OF_MONTH, 1) }
        if (c.get(Calendar.YEAR) != monthCal.get(Calendar.YEAR) ||
            c.get(Calendar.MONTH) != monthCal.get(Calendar.MONTH)
        ) {
            monthCal = c
        }
    }

    fun selectDay(dateKey: String) {
        selected = dateKey
        syncMonthTo(dateKey)
    }

    fun openCreate(dateKey: String, defaultStartHour: Int? = null) {
        editingEvent = null
        formDate = dateKey
        val nowHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val h = (defaultStartHour ?: ((nowHour + 1).coerceAtMost(22))).coerceIn(0, 23)
        newTime = formatRange(h * 60, ((h + 1) * 60).coerceAtMost(24 * 60))
        newName = ""
        newNn = false
        newRec = "none"
        newRi = 1
        newRd = emptySet()
        sheetOpen = true
    }

    fun openEdit(e: JSONObject, dateKey: String) {
        editingEvent = e.optLong("id")
        formDate = dateKey
        newTime = e.optString("t")
        newName = e.optString("n")
        newNn = e.optBoolean("nn")
        newRec = e.optString("rec", "none")
        newRi = e.optInt("ri", 1).coerceAtLeast(1)
        newRd = e.optString("rd").split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        sheetOpen = true
    }

    fun closeSheet() {
        sheetOpen = false
        editingEvent = null
    }

    fun shiftByCurrentMode(dir: Int) {
        when (viewMode) {
            CalViewMode.DAY -> selectDay(addDays(selected, dir))
            CalViewMode.THREE_DAYS -> selectDay(addDays(selected, dir * 3))
            CalViewMode.MONTH -> {
                val next = (monthCal.clone() as Calendar).apply { add(Calendar.MONTH, dir) }
                monthCal = next
            }
        }
    }

    val visibleDays = remember(selected, viewMode) {
        when (viewMode) {
            CalViewMode.DAY -> listOf(selected)
            CalViewMode.THREE_DAYS -> listOf(selected, addDays(selected, 1), addDays(selected, 2))
            CalViewMode.MONTH -> emptyList()
        }
    }

    /* ----- Portée récurrence (modale plein écran arrondie) ----- */
    scopeAsk?.let { (id, action) ->
        val orig = events.find { it.optLong("id") == id }
        if (orig == null) {
            scopeAsk = null
        } else {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Bw.Black.copy(alpha = 0.85f))
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(26.dp))
                        .background(Bw.G1, RoundedCornerShape(26.dp))
                        .border(1.dp, Bw.G3, RoundedCornerShape(26.dp))
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Label(if (action == "edit") "Modifier la récurrence" else "Supprimer la récurrence")
                    Text(
                        orig.optString("n"),
                        color = Bw.White,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        "Occurrence du ${frDate(formDate)}",
                        color = Bw.G5,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(6.dp))
                    BwButton(
                        if (action == "edit") "Cet événement uniquement" else "Cette occurrence uniquement"
                    ) {
                        if (action == "edit") {
                            Store.detachOccurrence(id, formDate, newTime.trim(), newName.trim(), newNn)
                            Flash.show("Cette occurrence modifiée")
                        } else {
                            Store.excludeOccurrence(id, formDate)
                            Flash.show("Cette occurrence supprimée")
                        }
                        scopeAsk = null
                        closeSheet()
                        bump()
                    }
                    BwButton(
                        if (action == "edit") "Toute la série" else "Supprimer toute la série",
                        ghost = true
                    ) {
                        if (action == "edit") {
                            Store.updateEvent(
                                id,
                                orig.optString("d"),
                                newTime.trim(),
                                newName.trim(),
                                newNn,
                                newRec,
                                newRi,
                                newRd.sorted().joinToString(",")
                            )
                            Flash.show("Série modifiée")
                        } else {
                            Store.removeEvent(id)
                            Flash.show("Série supprimée")
                        }
                        scopeAsk = null
                        closeSheet()
                        bump()
                    }
                    BwButton("Annuler", ghost = true) { scopeAsk = null }
                }
            }
            return
        }
    }

    Box(Modifier.fillMaxSize().background(Bw.Black)) {
        Column(Modifier.fillMaxSize()) {
            /* ===== Barre supérieure façon Google Calendar ===== */
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                if (viewMode != CalViewMode.MONTH) miniMonthOpen = !miniMonthOpen
                            }
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                    ) {
                        Text(
                            frMonthYear(monthCal),
                            color = Bw.White,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (viewMode != CalViewMode.MONTH) {
                            Spacer(Modifier.width(4.dp))
                            Text(if (miniMonthOpen) "▴" else "▾", color = Bw.G5, fontSize = 14.sp)
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RoundIconButton("‹") { shiftByCurrentMode(-1) }
                        RoundIconButton("›") { shiftByCurrentMode(1) }
                        // Bouton "Aujourd'hui" façon Google Calendar (carré arrondi avec le numéro du jour)
                        Box(
                            Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (selected == todayKey) Bw.White else Bw.G1, RoundedCornerShape(10.dp))
                                .border(1.dp, if (selected == todayKey) Bw.White else Bw.G3, RoundedCornerShape(10.dp))
                                .clickable {
                                    selectDay(todayKey)
                                    miniMonthOpen = false
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                "$todayDayNum",
                                color = if (selected == todayKey) Bw.Black else Bw.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        // Bouton Agendas externes
                        Text(
                            if (calGranted && syncedCount > 0) "AG. $syncedCount" else "AG.",
                            color = if (syncedCount > 0) Bw.Black else Bw.G5,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (syncedCount > 0) Bw.White else Bw.G1, RoundedCornerShape(50))
                                .border(1.dp, if (syncedCount > 0) Bw.White else Bw.G3, RoundedCornerShape(50))
                                .clickable {
                                    if (!calGranted) askCalendar.launch(android.Manifest.permission.READ_CALENDAR)
                                    else calPickerOpen = true
                                }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                }

                /* ----- Sélecteur de vue pilule : JOUR | 3J | MOIS ----- */
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(50))
                        .background(Bw.G1, RoundedCornerShape(50))
                        .border(1.dp, Bw.G2, RoundedCornerShape(50))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    CalViewMode.entries.forEach { mode ->
                        val active = mode == viewMode
                        Text(
                            mode.label,
                            color = if (active) Bw.Black else Bw.G5,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 1.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(50))
                                .background(if (active) Bw.White else Bw.G1, RoundedCornerShape(50))
                                .clickable {
                                    viewMode = mode
                                    if (mode == CalViewMode.MONTH) miniMonthOpen = false
                                }
                                .padding(vertical = 8.dp)
                        )
                    }
                }
            }

            /* ===== Mini calendrier mensuel repliable (en vue Jour / 3J) ===== */
            if (viewMode != CalViewMode.MONTH && miniMonthOpen) {
                MiniMonthGrid(
                    monthCal = monthCal,
                    selected = selected,
                    todayKey = todayKey,
                    events = events,
                    extBusy = extBusy,
                    onPick = {
                        selectDay(it)
                        miniMonthOpen = false
                    }
                )
            }

            /* ===== Bandeau de la semaine (en vue Jour / 3J) ===== */
            if (viewMode != CalViewMode.MONTH) {
                val weekStart = mondayOf(selected)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    for (i in 0..6) {
                        val k = addDays(weekStart, i)
                        val c = calOf(k)
                        val dayNum = c.get(Calendar.DAY_OF_MONTH)
                        val isSel = k == selected
                        val isToday = k == todayKey
                        val busy = events.any { Schedule.eventOccursOn(it, k) } || k in extBusy
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { selectDay(k) }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                FR_DAYS[i],
                                color = if (isSel || isToday) Bw.White else Bw.G4,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Box(
                                Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .then(
                                        when {
                                            isSel -> Modifier.background(Bw.White, CircleShape)
                                            isToday -> Modifier.border(1.5.dp, Bw.White, CircleShape)
                                            else -> Modifier
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "$dayNum",
                                    color = if (isSel) Bw.Black else Bw.White,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSel || isToday) FontWeight.ExtraBold else FontWeight.Medium
                                )
                            }
                            Box(
                                Modifier
                                    .size(4.dp)
                                    .clip(CircleShape)
                                    .background(if (busy) (if (isSel) Bw.White else Bw.G4) else Bw.Black)
                            )
                        }
                    }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(Bw.G2))

                /* ===== Frise horaire Google Calendar (JOUR / 3J) ===== */
                GoogleTimelineView(
                    days = visibleDays,
                    todayKey = todayKey,
                    events = events,
                    ctx = ctx,
                    calGranted = calGranted,
                    calVersion = calVersion,
                    hourHeight = if (viewMode == CalViewMode.DAY) 60.dp else 56.dp,
                    onTapSlot = { dayKey, hour -> openCreate(dayKey, hour) },
                    onTapEvent = { e, dayKey -> openEdit(e, dayKey) },
                    onTapDayHeader = { dayKey ->
                        selectDay(dayKey)
                        viewMode = CalViewMode.DAY
                    }
                )
            } else {
                /* ===== Vue MOIS façon Google Calendar avec pastilles d'événements ===== */
                FullMonthView(
                    monthCal = monthCal,
                    selected = selected,
                    todayKey = todayKey,
                    events = events,
                    extBusy = extBusy,
                    onPickDay = { dayKey ->
                        selectDay(dayKey)
                        viewMode = CalViewMode.DAY
                    }
                )
            }
        }

        /* ===== Bouton flottant `+` façon Google Calendar ===== */
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 20.dp, bottom = 20.dp)
                .size(56.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(Bw.White, RoundedCornerShape(18.dp))
                .clickable { openCreate(selected) },
            contentAlignment = Alignment.Center
        ) {
            Text(
                "+",
                color = Bw.Black,
                fontSize = 30.sp,
                fontWeight = FontWeight.Light
            )
        }

        /* ===== Sheet de création / édition d'événement ===== */
        if (sheetOpen) {
            EventEditorSheet(
                editing = editingEvent != null,
                dateKey = formDate,
                onShiftDate = { delta -> formDate = addDays(formDate, delta) },
                title = newName,
                onTitleChange = { newName = it },
                time = newTime,
                onTimeChange = { newTime = it },
                nn = newNn,
                onNnToggle = { newNn = !newNn },
                rec = newRec,
                onRecChange = { newRec = it },
                ri = newRi,
                onRiChange = { newRi = it.coerceIn(1, 30) },
                rd = newRd,
                onRdChange = { newRd = it },
                onSave = {
                    val id = editingEvent
                    if (id == null) {
                        Store.addEvent(
                            formDate,
                            newTime.trim(),
                            newName.trim(),
                            newNn,
                            newRec,
                            newRi,
                            newRd.sorted().joinToString(",")
                        )
                        Flash.show("Événement ajouté")
                        closeSheet()
                        bump()
                    } else {
                        val orig = events.find { it.optLong("id") == id }
                        if (orig?.optString("rec", "none") != "none") {
                            scopeAsk = id to "edit"
                        } else {
                            Store.updateEvent(
                                id,
                                formDate,
                                newTime.trim(),
                                newName.trim(),
                                newNn,
                                newRec,
                                newRi,
                                newRd.sorted().joinToString(",")
                            )
                            Flash.show("Événement modifié")
                            closeSheet()
                            bump()
                        }
                    }
                },
                onDelete = editingEvent?.let { id ->
                    {
                        val orig = events.find { it.optLong("id") == id }
                        if (orig?.optString("rec", "none") != "none") {
                            scopeAsk = id to "delete"
                        } else {
                            Store.removeEvent(id)
                            Flash.show("Événement supprimé")
                            closeSheet()
                            bump()
                        }
                    }
                },
                onDismiss = { closeSheet() }
            )
        }

        /* ===== Sheet de sélection des agendas externes du téléphone ===== */
        if (calPickerOpen) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Bw.Black.copy(alpha = 0.78f))
                    .clickable { calPickerOpen = false },
                contentAlignment = Alignment.BottomCenter
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(Bw.G1, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .border(1.dp, Bw.G3, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .clickable(enabled = false) {}
                        .padding(22.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(38.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Bw.G3)
                    )
                    Text(
                        "Agendas du téléphone",
                        color = Bw.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Text(
                        "Lecture seule — affichés dans la frise sans affecter ta streak.",
                        color = Bw.G5,
                        fontSize = 12.sp
                    )
                    if (phoneCals.isEmpty()) {
                        Text(
                            "Aucun calendrier détecté sur ce téléphone.",
                            color = Bw.G4,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    } else {
                        phoneCals.forEach { c ->
                            val on = c.id in syncedCals
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (on) Bw.G2 else Bw.Black, RoundedCornerShape(14.dp))
                                    .border(1.dp, if (on) Bw.White else Bw.G2, RoundedCornerShape(14.dp))
                                    .clickable {
                                        Store.toggleCalendar(c.id)
                                        Flash.show(if (on) "${c.name} masqué" else "${c.name} affiché")
                                        calVersion++
                                    }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    Modifier
                                        .size(20.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .then(
                                            if (on) Modifier.background(Bw.White, RoundedCornerShape(6.dp))
                                            else Modifier.border(1.5.dp, Bw.G4, RoundedCornerShape(6.dp))
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (on) Text("✕", color = Bw.Black, fontSize = 10.sp, fontWeight = FontWeight.Black)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(c.name, color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                    if (c.account.isNotBlank() && c.account != c.name) {
                                        Text(c.account, color = Bw.G4, fontSize = 11.sp)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    BwButton("Terminer") { calPickerOpen = false }
                }
            }
        }
    }
}

@Composable
private fun RoundIconButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Bw.G1, CircleShape)
            .border(1.dp, Bw.G2, CircleShape)
            .clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = Bw.White, fontSize = 18.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MiniMonthGrid(
    monthCal: Calendar,
    selected: String,
    todayKey: String,
    events: List<JSONObject>,
    extBusy: Set<String>,
    onPick: (String) -> Unit
) {
    val firstOffset = (monthCal.get(Calendar.DAY_OF_WEEK) + 5) % 7
    val daysInMonth = monthCal.getActualMaximum(Calendar.DAY_OF_MONTH)
    val rows = (firstOffset + daysInMonth + 6) / 7
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(Bw.G1, RoundedCornerShape(20.dp))
            .border(1.dp, Bw.G2, RoundedCornerShape(20.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(Modifier.fillMaxWidth()) {
            FR_DAYS.forEach {
                Text(
                    it,
                    color = Bw.G4,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth()) {
                for (c in 0 until 7) {
                    val dayNum = r * 7 + c - firstOffset + 1
                    if (dayNum in 1..daysInMonth) {
                        val dCal = (monthCal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dayNum) }
                        val key = keyOf(dCal)
                        val isSel = key == selected
                        val isToday = key == todayKey
                        val busy = events.any { Schedule.eventOccursOn(it, key) } || key in extBusy
                        Column(
                            Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onPick(key) }
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Box(
                                Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .then(
                                        when {
                                            isSel -> Modifier.background(Bw.White, CircleShape)
                                            isToday -> Modifier.border(1.dp, Bw.White, CircleShape)
                                            else -> Modifier
                                        }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    "$dayNum",
                                    color = if (isSel) Bw.Black else Bw.White,
                                    fontSize = 12.sp,
                                    fontWeight = if (isSel || isToday) FontWeight.ExtraBold else FontWeight.Normal
                                )
                            }
                            if (busy) {
                                Spacer(Modifier.height(2.dp))
                                Box(Modifier.size(3.dp).clip(CircleShape).background(if (isSel) Bw.White else Bw.G5))
                            }
                        }
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun GoogleTimelineView(
    days: List<String>,
    todayKey: String,
    events: List<JSONObject>,
    ctx: android.content.Context,
    calGranted: Boolean,
    calVersion: Int,
    hourHeight: Dp,
    onTapSlot: (String, Int) -> Unit,
    onTapEvent: (JSONObject, String) -> Unit,
    onTapDayHeader: (String) -> Unit
) {
    val timeAxisWidth = 48.dp
    val totalHeight = hourHeight * 24
    val scrollState = rememberScrollState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val nowCal = Calendar.getInstance()
    val nowMin = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)

    // Scroll automatique près de l'heure actuelle au premier affichage
    LaunchedEffect(Unit) {
        val targetHour = (nowCal.get(Calendar.HOUR_OF_DAY) - 1).coerceAtLeast(0)
        val px = with(density) { (hourHeight * targetHour).roundToPx() }
        scrollState.scrollTo(px)
    }

    val dayData = remember(days, events, calGranted, calVersion) {
        days.associateWith { d ->
            val ownList = events.filter { Schedule.eventOccursOn(it, d) }
            val extList = if (calGranted) CalSync.on(ctx, d) else emptyList()
            val allDay = mutableListOf<TimelineEntry>()
            val timed = mutableListOf<TimelineEntry>()

            ownList.forEach { e ->
                val t = e.optString("t").trim()
                val rng = parseEventRange(t)
                val entry = TimelineEntry(
                    id = "own_${e.optLong("id")}",
                    startMin = rng?.first ?: -1,
                    endMin = rng?.second ?: -1,
                    title = e.optString("n"),
                    timeLabel = t,
                    nn = e.optBoolean("nn"),
                    recurring = e.optString("rec", "none") != "none",
                    calendarLabel = null,
                    own = e
                )
                if (rng == null) allDay.add(entry) else timed.add(entry)
            }
            extList.forEach { x ->
                val rng = if (x.allDay) null else parseEventRange(x.time)
                val entry = TimelineEntry(
                    id = "ext_${x.id}_${x.day}",
                    startMin = rng?.first ?: -1,
                    endMin = rng?.second ?: -1,
                    title = x.title,
                    timeLabel = x.time,
                    nn = false,
                    recurring = false,
                    calendarLabel = x.calendar,
                    own = null
                )
                if (rng == null) allDay.add(entry) else timed.add(entry)
            }
            allDay to layoutEntries(timed)
        }
    }

    // En-tête multi-jours (utile en vue 3J)
    if (days.size > 1) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = timeAxisWidth, end = 8.dp, top = 6.dp, bottom = 4.dp)
        ) {
            days.forEach { d ->
                val c = calOf(d)
                val isToday = d == todayKey
                val dow = (c.get(Calendar.DAY_OF_WEEK) + 5) % 7
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onTapDayHeader(d) }
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        FR_DAYS_SHORT[dow],
                        color = if (isToday) Bw.White else Bw.G4,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "${c.get(Calendar.DAY_OF_MONTH)}",
                        color = if (isToday) Bw.Black else Bw.White,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .then(
                                if (isToday) Modifier.background(Bw.White, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp)
                                else Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                    )
                }
            }
        }
    }

    // Bandeau "Toute la journée" (blocs sans heure + événements journée entière)
    val hasAnyAllDay = dayData.values.any { it.first.isNotEmpty() }
    if (hasAnyAllDay) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = timeAxisWidth, end = 8.dp, top = 4.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            days.forEach { d ->
                val allDayList = dayData[d]?.first.orEmpty()
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    allDayList.forEach { entry ->
                        val isOwn = entry.own != null
                        Text(
                            (if (entry.nn) "NN · " else "") + entry.title,
                            color = if (entry.nn) Bw.Black else if (isOwn) Bw.White else Bw.G5,
                            fontSize = 11.sp,
                            fontWeight = if (isOwn) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        entry.nn -> Bw.White
                                        isOwn -> Bw.G2
                                        else -> Bw.G1
                                    },
                                    RoundedCornerShape(8.dp)
                                )
                                .border(1.dp, if (isOwn) Bw.G3 else Bw.G2, RoundedCornerShape(8.dp))
                                .clickable(enabled = isOwn) { entry.own?.let { onTapEvent(it, d) } }
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Bw.G2))
    }

    // Grille horaire scrollable
    Row(
        Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(end = 8.dp, bottom = 88.dp)
    ) {
        // Colonne des heures
        Column(Modifier.width(timeAxisWidth)) {
            for (h in 0..23) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(hourHeight),
                    contentAlignment = Alignment.TopEnd
                ) {
                    Text(
                        if (h == 0) "" else String.format(Locale.FRANCE, "%02d:00", h),
                        color = Bw.G4,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(end = 8.dp).offset(y = (-6).dp)
                    )
                }
            }
        }

        // Colonnes des jours
        Row(Modifier.weight(1f).height(totalHeight)) {
            days.forEach { d ->
                val placedList = dayData[d]?.second.orEmpty()
                val isToday = d == todayKey
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .border(width = 0.5.dp, color = Bw.G2)
                ) {
                    val colWidth = maxWidth
                    // Lignes horaires cliquables
                    Column(Modifier.fillMaxSize()) {
                        for (h in 0..23) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(hourHeight)
                                    .clickable { onTapSlot(d, h) }
                            ) {
                                Box(Modifier.fillMaxWidth().height(0.5.dp).background(Bw.G2))
                            }
                        }
                    }

                    // Événements positionnés
                    placedList.forEach { p ->
                        val e = p.entry
                        val topDp = hourHeight * (e.startMin / 60f)
                        val durHours = ((e.endMin - e.startMin).coerceAtLeast(30)) / 60f
                        val hDp = (hourHeight * durHours).coerceAtLeast(34.dp)
                        val wDp = colWidth / p.cols
                        val xDp = wDp * p.col
                        val isOwn = e.own != null

                        Box(
                            Modifier
                                .offset(x = xDp + 2.dp, y = topDp + 1.dp)
                                .width((wDp - 4.dp).coerceAtLeast(24.dp))
                                .height((hDp - 2.dp).coerceAtLeast(30.dp))
                                .clip(RoundedCornerShape(11.dp))
                                .background(
                                    when {
                                        e.nn -> Bw.White
                                        isOwn -> Bw.G2
                                        else -> Bw.G1
                                    },
                                    RoundedCornerShape(11.dp)
                                )
                                .border(
                                    1.dp,
                                    when {
                                        e.nn -> Bw.White
                                        isOwn -> Bw.G3
                                        else -> Bw.G2
                                    },
                                    RoundedCornerShape(11.dp)
                                )
                                .clickable(enabled = isOwn) { e.own?.let { onTapEvent(it, d) } }
                        ) {
                            if (isOwn && !e.nn) {
                                Box(
                                    Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(Bw.White)
                                )
                            }
                            Column(
                                Modifier
                                    .fillMaxSize()
                                    .padding(
                                        start = if (isOwn && !e.nn) 9.dp else 8.dp,
                                        end = 6.dp,
                                        top = 5.dp,
                                        bottom = 4.dp
                                    ),
                                verticalArrangement = Arrangement.spacedBy(1.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        e.title,
                                        color = if (e.nn) Bw.Black else if (isOwn) Bw.White else Bw.G5,
                                        fontSize = if (days.size > 1) 11.sp else 12.sp,
                                        fontWeight = if (isOwn) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = if (hDp >= 52.dp) 2 else 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (e.recurring && days.size == 1) {
                                        Text(
                                            "↻",
                                            color = if (e.nn) Bw.Black else Bw.G5,
                                            fontSize = 11.sp
                                        )
                                    }
                                    if (e.nn && days.size == 1) {
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            "NN",
                                            color = Bw.White,
                                            fontSize = 8.sp,
                                            fontWeight = FontWeight.Black,
                                            modifier = Modifier
                                                .background(Bw.Black, RoundedCornerShape(50))
                                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                                if (hDp >= 44.dp) {
                                    Text(
                                        if (isOwn) e.timeLabel else "${e.timeLabel} · ${e.calendarLabel ?: ""}",
                                        color = if (e.nn) Bw.G3 else Bw.G4,
                                        fontSize = 10.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    // Ligne de l'heure actuelle (façon Google Calendar)
                    if (isToday) {
                        val nowY = hourHeight * (nowMin / 60f)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .offset(y = nowY - 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(Modifier.size(8.dp).clip(CircleShape).background(Bw.White))
                            Box(Modifier.weight(1f).height(2.dp).background(Bw.White))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FullMonthView(
    monthCal: Calendar,
    selected: String,
    todayKey: String,
    events: List<JSONObject>,
    extBusy: Set<String>,
    onPickDay: (String) -> Unit
) {
    val firstOffset = (monthCal.get(Calendar.DAY_OF_WEEK) + 5) % 7
    val daysInMonth = monthCal.getActualMaximum(Calendar.DAY_OF_MONTH)
    val rows = (firstOffset + daysInMonth + 6) / 7

    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(Modifier.fillMaxWidth().padding(bottom = 6.dp)) {
            FR_DAYS.forEach {
                Text(
                    it,
                    color = Bw.G4,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (r in 0 until rows) {
                Row(
                    Modifier.fillMaxWidth().weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (c in 0 until 7) {
                        val dayNum = r * 7 + c - firstOffset + 1
                        if (dayNum in 1..daysInMonth) {
                            val dCal = (monthCal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dayNum) }
                            val key = keyOf(dCal)
                            val isToday = key == todayKey
                            val isSel = key == selected
                            val dayEvs = events.filter { Schedule.eventOccursOn(it, key) }
                                .sortedBy { parseEventRange(it.optString("t"))?.first ?: Int.MAX_VALUE }
                            val hasExt = key in extBusy

                            Column(
                                Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (isSel) Bw.G2 else Bw.G1, RoundedCornerShape(12.dp))
                                    .border(
                                        1.dp,
                                        if (isToday) Bw.White else Bw.G2,
                                        RoundedCornerShape(12.dp)
                                    )
                                    .clickable { onPickDay(key) }
                                    .padding(4.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Box(
                                    Modifier
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(if (isToday) Bw.White else Bw.G1, CircleShape)
                                        .align(Alignment.CenterHorizontally),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "$dayNum",
                                        color = if (isToday) Bw.Black else Bw.White,
                                        fontSize = 11.sp,
                                        fontWeight = if (isToday || isSel) FontWeight.ExtraBold else FontWeight.Medium
                                    )
                                }
                                dayEvs.take(3).forEach { e ->
                                    val nn = e.optBoolean("nn")
                                    Text(
                                        e.optString("n"),
                                        color = if (nn) Bw.Black else Bw.White,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(if (nn) Bw.White else Bw.G3, RoundedCornerShape(4.dp))
                                            .padding(horizontal = 3.dp, vertical = 1.dp)
                                    )
                                }
                                if (dayEvs.size > 3) {
                                    Text(
                                        "+${dayEvs.size - 3}",
                                        color = Bw.G5,
                                        fontSize = 8.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 2.dp)
                                    )
                                } else if (hasExt) {
                                    Box(
                                        Modifier
                                            .width(12.dp)
                                            .height(3.dp)
                                            .clip(RoundedCornerShape(50))
                                            .background(Bw.G4)
                                            .align(Alignment.CenterHorizontally)
                                    )
                                }
                            }
                        } else {
                            Spacer(Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(74.dp))
    }
}

@Composable
private fun EventEditorSheet(
    editing: Boolean,
    dateKey: String,
    onShiftDate: (Int) -> Unit,
    title: String,
    onTitleChange: (String) -> Unit,
    time: String,
    onTimeChange: (String) -> Unit,
    nn: Boolean,
    onNnToggle: () -> Unit,
    rec: String,
    onRecChange: (String) -> Unit,
    ri: Int,
    onRiChange: (Int) -> Unit,
    rd: Set<Int>,
    onRdChange: (Set<Int>) -> Unit,
    onSave: () -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val recItems = listOf("none" to "Une fois", "daily" to "Jour", "weekly" to "Sem.", "monthly" to "Mois")
    val durations = listOf(30 to "30m", 60 to "1h", 90 to "1h30", 120 to "2h")

    fun applyDuration(mins: Int) {
        val start = parseEventRange(time)?.first ?: (Calendar.getInstance().get(Calendar.HOUR_OF_DAY) * 60)
        onTimeChange(formatRange(start, (start + mins).coerceAtMost(24 * 60)))
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Bw.Black.copy(alpha = 0.78f))
            .clickable { onDismiss() },
        contentAlignment = Alignment.BottomCenter
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .background(Bw.G1, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .border(1.dp, Bw.G3, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .clickable(enabled = false) {}
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .width(40.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Bw.G3)
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (editing) "Modifier le bloc" else "Nouveau bloc",
                    color = Bw.White,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    "✕",
                    color = Bw.G5,
                    fontSize = 16.sp,
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Bw.G2, CircleShape)
                        .clickable { onDismiss() }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }

            OutlinedTextField(
                value = title,
                onValueChange = onTitleChange,
                label = { Text("TITRE", fontSize = 10.sp, letterSpacing = 1.5.sp) },
                placeholder = { Text("Ex. Deep work, Sport…", color = Bw.G4) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                modifier = Modifier.fillMaxWidth()
            )

            // Sélecteur de date rapide
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(Bw.Black, RoundedCornerShape(14.dp))
                    .border(1.dp, Bw.G2, RoundedCornerShape(14.dp))
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                RoundIconButton("‹") { onShiftDate(-1) }
                Text(
                    frDate(dateKey),
                    color = Bw.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp
                )
                RoundIconButton("›") { onShiftDate(1) }
            }

            OutlinedTextField(
                value = time,
                onValueChange = onTimeChange,
                label = { Text("HORAIRE", fontSize = 10.sp, letterSpacing = 1.5.sp) },
                placeholder = { Text("14h00–15h00 (vide = journée)", color = Bw.G4) },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = bwFieldColors(),
                textStyle = TextStyle(fontSize = 14.sp),
                modifier = Modifier.fillMaxWidth()
            )

            // Raccourcis de durée façon Google Calendar
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                durations.forEach { (mins, lbl) ->
                    Text(
                        lbl,
                        color = Bw.G5,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(Bw.G2, RoundedCornerShape(50))
                            .clickable { applyDuration(mins) }
                            .padding(vertical = 7.dp)
                    )
                }
                Text(
                    "Jour",
                    color = if (time.isBlank()) Bw.Black else Bw.G5,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(50))
                        .background(if (time.isBlank()) Bw.White else Bw.G2, RoundedCornerShape(50))
                        .clickable { onTimeChange("") }
                        .padding(vertical = 7.dp)
                )
            }

            // Toggle Non négociable
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (nn) Bw.White else Bw.Black, RoundedCornerShape(14.dp))
                    .border(1.dp, if (nn) Bw.White else Bw.G3, RoundedCornerShape(14.dp))
                    .clickable { onNnToggle() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    "Non négociable (NN)",
                    color = if (nn) Bw.Black else Bw.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    if (nn) "ACTIF" else "INACTIF",
                    color = if (nn) Bw.Black else Bw.G4,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp
                )
            }

            // Récurrence segmentée
            Label("Répétition")
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(50))
                    .background(Bw.Black, RoundedCornerShape(50))
                    .border(1.dp, Bw.G2, RoundedCornerShape(50))
                    .padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                recItems.forEach { (value, lbl) ->
                    val active = rec == value
                    Text(
                        lbl,
                        color = if (active) Bw.Black else Bw.G5,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(50))
                            .background(if (active) Bw.White else Bw.Black, RoundedCornerShape(50))
                            .clickable { onRecChange(value) }
                            .padding(vertical = 8.dp)
                    )
                }
            }

            if (rec != "none") {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        "Tous les",
                        color = Bw.G5,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RoundIconButton("−") { if (ri > 1) onRiChange(ri - 1) }
                        Text("$ri", color = Bw.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold)
                        RoundIconButton("+") { if (ri < 30) onRiChange(ri + 1) }
                        Text(
                            when (rec) {
                                "daily" -> if (ri > 1) "jours" else "jour"
                                "weekly" -> if (ri > 1) "sem." else "sem."
                                else -> "mois"
                            },
                            color = Bw.G5,
                            fontSize = 12.sp
                        )
                    }
                }
                if (rec == "weekly") {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FR_DAYS.forEachIndexed { idx, d ->
                            val on = idx in rd
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(38.dp)
                                    .clip(CircleShape)
                                    .background(if (on) Bw.White else Bw.Black, CircleShape)
                                    .border(1.dp, if (on) Bw.White else Bw.G3, CircleShape)
                                    .clickable {
                                        onRdChange(if (on) rd - idx else rd + idx)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    d,
                                    color = if (on) Bw.Black else Bw.G5,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            BwButton(
                if (editing) "Enregistrer" else "Ajouter",
                enabled = title.isNotBlank()
            ) { onSave() }
            if (onDelete != null) {
                BwButton("Supprimer", ghost = true) { onDelete() }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

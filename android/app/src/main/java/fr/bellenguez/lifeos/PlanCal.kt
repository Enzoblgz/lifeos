package fr.bellenguez.lifeos

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import kotlinx.coroutines.launch
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * PLAN — calendrier et planning fusionnés.
 * Grille du mois → jour sélectionné → blocs du jour (éditables) + événements.
 * Les plans types (LUN–VEN / SAM / DIM) restent éditables en bas.
 */

private val FR_DAYS = listOf("L", "M", "M", "J", "V", "S", "D")

/** Colonne des heures : assez large pour "6h30–7h25" sans couper le nombre en deux. */
private val TIME_COL = 74.dp

/** Une ligne de la journée : soit un bloc LifeOS (`own`), soit un rendez-vous externe. */
private class DayRow(
    val at: Int,
    val own: org.json.JSONObject? = null,
    val ext: CalSync.Ext? = null
)

private fun keyOf(cal: Calendar): String =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

private fun frDate(key: String): String = try {
    val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
    SimpleDateFormat("EEE d MMM", Locale.FRANCE).format(d).uppercase()
} catch (e: Exception) { key }

private fun dayNameOf(key: String): String = try {
    val cal = Calendar.getInstance().apply {
        time = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!
    }
    when (cal.get(Calendar.DAY_OF_WEEK)) {
        Calendar.SUNDAY -> Schedule.DAY_SUNDAY
        Calendar.SATURDAY -> Schedule.DAY_SATURDAY
        else -> Schedule.DAY_WEEKDAY
    }
} catch (e: Exception) { Schedule.DAY_WEEKDAY }

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun PlanCalScreen(onChange: () -> Unit) {
    var version by remember { mutableIntStateOf(0) }
    var monthCal by remember {
        mutableStateOf(Calendar.getInstance().apply { set(Calendar.DAY_OF_MONTH, 1) })
    }
    var selected by remember { mutableStateOf(Store.dateKey(0)) }
    var newTime by remember { mutableStateOf("") }
    var newName by remember { mutableStateOf("") }
    var newNn by remember { mutableStateOf(false) }
    var newRec by remember { mutableStateOf("none") }
    var newRi by remember { mutableIntStateOf(1) }              // tous les N
    var newRd by remember { mutableStateOf(setOf<Int>()) }      // jours choisis, lundi = 0
    var editingEvent by remember { mutableStateOf<Long?>(null) } // appui long → édition
    // Récurrence façon Google Calendar : modifier/supprimer demande la portée —
    // cette occurrence seulement (la série est trouée via `exd`) ou toute la série.
    var scopeAsk by remember { mutableStateOf<Pair<Long, String>?>(null) } // id → "edit" | "delete"

    val todayKey = Store.dateKey(0)
    val events = remember(version) { Store.events() }
    val recLabels = mapOf("none" to "UNIQUE", "daily" to "JOUR", "weekly" to "SEM.", "monthly" to "MOIS")

    /* ----- Calendriers du téléphone (lecture seule, cf. CalSync) ----- */
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var calVersion by remember { mutableIntStateOf(0) }
    var calGranted by remember { mutableStateOf(CalSync.granted(ctx)) }
    var calPickerOpen by remember { mutableStateOf(false) }
    val askCalendar = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { ok -> calGranted = ok; calVersion++; if (ok) calPickerOpen = true }
    val phoneCals = remember(calGranted, calVersion) { CalSync.calendars(ctx) }
    val syncedCals = remember(calGranted, calVersion) { Store.syncedCalendars() }
    val extEvents = remember(calGranted, calVersion, selected) { CalSync.on(ctx, selected) }
    val extBusy = remember(calGranted, calVersion, monthCal) {
        val first = (monthCal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) }
        val next = (first.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
        CalSync.busyDays(ctx, keyOf(first), keyOf(next))
    }

    fun bump() { version++; onChange() }

    fun resetForm() {
        newTime = ""; newName = ""; newNn = false; newRec = "none"
        newRi = 1; newRd = emptySet(); editingEvent = null
    }


    val dayEvents = events
        .filter { Schedule.eventOccursOn(it, selected) }
        .sortedBy { it.optString("t") }

    /* Une seule journée, une seule liste : les blocs LifeOS et les rendez-vous des
       calendriers du téléphone sont fondus et triés à l'heure. Les afficher en deux
       paquets donnait un 6h30 Google sous un 22h LifeOS — illisible. */
    val dayRows = remember(dayEvents, extEvents) {
        (dayEvents.map { e ->
            val t = e.optString("t")
            DayRow(if (t.isBlank()) Int.MAX_VALUE else Schedule.parseRange(t).first, own = e)
        } + extEvents.map { x ->
            DayRow(x.startMin, ext = x)
        }).sortedBy { it.at }
    }

    /* ----- Portée d'une modification sur un événement récurrent (plein écran) ----- */
    scopeAsk?.let { (id, action) ->
        val orig = events.find { it.optLong("id") == id }
        if (orig == null) { scopeAsk = null } else {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 28.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Label(if (action == "edit") "ÉVÉNEMENT RÉCURRENT — MODIFIER" else "ÉVÉNEMENT RÉCURRENT — SUPPRIMER")
                Spacer(Modifier.height(6.dp))
                Text(
                    orig.optString("n").uppercase(),
                    color = Bw.White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 1.sp
                )
                Text(
                    "Occurrence du ${frDate(selected)}",
                    color = Bw.G4, fontSize = 12.sp
                )
                Spacer(Modifier.height(26.dp))
                BwButton(
                    if (action == "edit") "Cet événement uniquement" else "Cette occurrence uniquement"
                ) {
                    if (action == "edit") {
                        // la série est trouée ce jour-là, un événement unique modifié la remplace
                        Store.detachOccurrence(id, selected, newTime.trim(), newName.trim(), newNn)
                        Flash.show("Cette occurrence modifiée")
                    } else {
                        Store.excludeOccurrence(id, selected)
                        Flash.show("Cette occurrence supprimée")
                    }
                    scopeAsk = null; resetForm(); bump()
                }
                Spacer(Modifier.height(10.dp))
                BwButton(if (action == "edit") "Tous les événements" else "Toute la série") {
                    if (action == "edit") {
                        // la série entière change (heure/nom/NN/récurrence) mais garde sa
                        // date d'origine : les occurrences passées ne disparaissent pas
                        Store.updateEvent(
                            id, orig.optString("d"),
                            newTime.trim(), newName.trim(), newNn, newRec,
                            newRi, newRd.sorted().joinToString(",")
                        )
                        Flash.show("Série modifiée")
                    } else {
                        Store.removeEvent(id)
                        Flash.show("Série supprimée")
                    }
                    scopeAsk = null; resetForm(); bump()
                }
                Spacer(Modifier.height(10.dp))
                BwButton("Annuler", ghost = true) { scopeAsk = null }
            }
            return
        }
    }

    // Appui long sur un événement → le formulaire doit venir sous les yeux, pas rester
    // sous le clavier. (Le clavier lui-même est géré par `imePadding()` sur la section.)
    // Index du formulaire : grille + intitulé + la liste fondue du jour.
    val formIndex = 2 + dayRows.size
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    androidx.compose.runtime.LaunchedEffect(editingEvent) {
        if (editingEvent != null) listState.animateScrollToItem(formIndex)
    }
    // Personne n'a le réflexe de baisser son clavier : dès qu'un champ prend le focus,
    // le formulaire entier se « lève » au-dessus du clavier (après son animation).
    val bringForm = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val liftScope = androidx.compose.runtime.rememberCoroutineScope()
    val liftOnFocus = Modifier.onFocusEvent { st ->
        if (st.isFocused) liftScope.launch { kotlinx.coroutines.delay(280); bringForm.bringIntoView() }
    }

    LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp)) {
        item {
            Label("Plan — calendrier et journées", modifier = Modifier.padding(vertical = 16.dp))

            /* ----- Grille du mois ----- */
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("‹", color = Bw.G4, fontSize = 24.sp,
                    modifier = Modifier
                        .clickable { monthCal = (monthCal.clone() as Calendar).apply { add(Calendar.MONTH, -1) } }
                        .padding(horizontal = 14.dp))
                Text(
                    SimpleDateFormat("MMMM yyyy", Locale.FRANCE).format(monthCal.time).uppercase(),
                    color = Bw.White, fontSize = 14.sp, fontWeight = FontWeight.Black, letterSpacing = 3.sp
                )
                Text("›", color = Bw.G4, fontSize = 24.sp,
                    modifier = Modifier
                        .clickable { monthCal = (monthCal.clone() as Calendar).apply { add(Calendar.MONTH, 1) } }
                        .padding(horizontal = 14.dp))
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth()) {
                FR_DAYS.forEach {
                    Text(it, color = Bw.G4, fontSize = 10.sp, fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                }
            }
            val firstOffset = ((monthCal.get(Calendar.DAY_OF_WEEK) + 5) % 7)
            val daysInMonth = monthCal.getActualMaximum(Calendar.DAY_OF_MONTH)
            val rows = (firstOffset + daysInMonth + 6) / 7
            for (r in 0 until rows) {
                Row(Modifier.fillMaxWidth()) {
                    for (c in 0 until 7) {
                        val dayNum = r * 7 + c - firstOffset + 1
                        if (dayNum in 1..daysInMonth) {
                            val dCal = (monthCal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, dayNum) }
                            val key = keyOf(dCal)
                            val isSel = key == selected
                            val isToday = key == todayKey
                            val busy = events.any { Schedule.eventOccursOn(it, key) } ||
                                key in extBusy
                            Box(
                                Modifier
                                    .weight(1f)
                                    .aspectRatio(1.1f)
                                    .padding(2.dp)
                                    .then(
                                        when {
                                            isSel -> Modifier.background(Bw.White)
                                            isToday -> Modifier.border(1.dp, Bw.White)
                                            else -> Modifier
                                        }
                                    )
                                    .clickable { selected = key; resetForm() },
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        "$dayNum",
                                        color = if (isSel) Bw.Black else Bw.White,
                                        fontSize = 13.sp,
                                        fontWeight = if (isToday || isSel) FontWeight.Black else FontWeight.Normal
                                    )
                                    if (busy) Text("•", color = if (isSel) Bw.Black else Bw.G5, fontSize = 9.sp, lineHeight = 9.sp)
                                }
                            }
                        } else Spacer(Modifier.weight(1f).aspectRatio(1.1f))
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        /* ----- Événements du jour sélectionné ----- */
        run {
            item {
                Spacer(Modifier.height(14.dp))
                Label("Événements du ${frDate(selected)} — appui long pour éditer", color = Bw.White)
                Spacer(Modifier.height(4.dp))
            }
            items(dayRows) { row ->
                if (row.own == null) {
                    /* ----- Rendez-vous d'un calendrier du téléphone -----
                       Lecture seule : ni cochable, ni éditable, ni supprimable ici. */
                    val x = row.ext!!
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            if (x.allDay) "JOUR" else x.time,
                            color = Bw.G4, fontSize = 10.sp, maxLines = 1,
                            modifier = Modifier.width(TIME_COL)
                        )
                        Text(
                            x.title.uppercase(),
                            color = Bw.G5, fontSize = 13.sp, fontWeight = FontWeight.Normal,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            x.calendar.take(12).uppercase(),
                            color = Bw.G4, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.border(1.dp, Bw.G3).padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                    return@items
                }
                val e = row.own
                Row(
                    Modifier
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {},
                            onLongClick = {
                                editingEvent = e.optLong("id")
                                newTime = e.optString("t")
                                newName = e.optString("n")
                                newNn = e.optBoolean("nn")
                                newRec = e.optString("rec", "none")
                                newRi = e.optInt("ri", 1).coerceAtLeast(1)
                                newRd = e.optString("rd").split(",")
                                    .mapNotNull { d -> d.trim().toIntOrNull() }.toSet()
                            }
                        )
                        .then(
                            if (editingEvent == e.optLong("id")) Modifier.border(1.dp, Bw.White).padding(6.dp)
                            else Modifier
                        )
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        e.optString("t"), color = Bw.G4, fontSize = 10.sp, maxLines = 1,
                        modifier = Modifier.width(TIME_COL)
                    )
                    Text(
                        e.optString("n").uppercase(),
                        color = Bw.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f)
                    )
                    if (e.optString("rec", "none") != "none") Text("↻ ", color = Bw.G4, fontSize = 12.sp)
                    if (e.optBoolean("nn")) {
                        Text("NN", color = Bw.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.border(1.dp, Bw.White).padding(horizontal = 3.dp))
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        "✕", color = Bw.G4, fontSize = 13.sp,
                        modifier = Modifier
                            .border(1.dp, Bw.G3)
                            .clickable {
                                // récurrent → demander la portée (occurrence ou série)
                                if (e.optString("rec", "none") != "none") {
                                    scopeAsk = e.optLong("id") to "delete"
                                } else {
                                    Store.removeEvent(e.optLong("id"))
                                    Flash.show("Événement supprimé")
                                    bump()
                                }
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
            item {
                Spacer(Modifier.height(6.dp))
                Column(Modifier.bringIntoViewRequester(bringForm)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newTime, onValueChange = { newTime = it },
                        label = { Text("HEURE", fontSize = 9.sp, letterSpacing = 2.sp) },
                        modifier = Modifier.width(88.dp).then(liftOnFocus), colors = bwFieldColors(),
                        textStyle = TextStyle(fontSize = 13.sp)
                    )
                    OutlinedTextField(
                        value = newName, onValueChange = { newName = it },
                        label = { Text("ÉVÉNEMENT", fontSize = 9.sp, letterSpacing = 2.sp) },
                        modifier = Modifier.weight(1f).then(liftOnFocus), colors = bwFieldColors(),
                        textStyle = TextStyle(fontSize = 13.sp)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "NN", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp,
                        color = if (newNn) Bw.Black else Bw.G4,
                        modifier = Modifier
                            .then(if (newNn) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                            .clickable { newNn = !newNn }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                    Text(
                        "↻ ${recLabels[newRec]}", fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp,
                        color = if (newRec != "none") Bw.White else Bw.G4,
                        modifier = Modifier
                            .border(1.dp, if (newRec != "none") Bw.White else Bw.G3)
                            .clickable {
                                val order = listOf("none", "daily", "weekly", "monthly")
                                newRec = order[(order.indexOf(newRec) + 1) % order.size]
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }

                /* ----- Récurrence personnalisée, façon Google Agenda -----
                   « tous les N jours/semaines/mois », et pour une répétition hebdomadaire,
                   les jours exacts. Rien ne s'affiche tant que le bloc ne se répète pas. */
                if (newRec != "none") {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("TOUS LES", color = Bw.G4, fontSize = 10.sp, letterSpacing = 2.sp)
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "−", color = Bw.White, fontSize = 16.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.border(1.dp, Bw.G3)
                                .clickable { if (newRi > 1) newRi-- }
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                        Text(
                            "$newRi", color = Bw.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center, modifier = Modifier.width(38.dp)
                        )
                        Text(
                            "+", color = Bw.White, fontSize = 16.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.border(1.dp, Bw.G3)
                                .clickable { if (newRi < 30) newRi++ }
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            when (newRec) {
                                "daily" -> if (newRi > 1) "JOURS" else "JOUR"
                                "weekly" -> if (newRi > 1) "SEMAINES" else "SEMAINE"
                                else -> if (newRi > 1) "MOIS" else "MOIS"
                            },
                            color = Bw.G4, fontSize = 10.sp, letterSpacing = 2.sp
                        )
                    }
                    if (newRec == "weekly") {
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            FR_DAYS.forEachIndexed { idx, d ->
                                val on = idx in newRd
                                Text(
                                    d, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                                    textAlign = TextAlign.Center,
                                    color = if (on) Bw.Black else Bw.G4,
                                    modifier = Modifier
                                        .weight(1f)
                                        .then(if (on) Modifier.background(Bw.White) else Modifier.border(1.dp, Bw.G3))
                                        .clickable {
                                            newRd = if (on) newRd - idx else newRd + idx
                                        }
                                        .padding(vertical = 8.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            if (newRd.isEmpty()) "Aucun jour choisi : le bloc garde le jour de sa date."
                            else "Se répète les jours en blanc.",
                            color = Bw.G4, fontSize = 10.sp
                        )
                    }
                }
                Spacer(Modifier.height(10.dp))
                BwButton(
                    if (editingEvent != null) "Modifier l'événement" else "Ajouter le ${frDate(selected)}",
                    enabled = newName.isNotBlank()
                ) {
                    val id = editingEvent
                    if (id == null) {
                        Store.addEvent(
                            selected, newTime.trim(), newName.trim(), newNn, newRec,
                            newRi, newRd.sorted().joinToString(",")
                        )
                        Flash.show("Événement ajouté")
                        resetForm(); bump()
                    } else {
                        val orig = events.find { it.optLong("id") == id }
                        if (orig?.optString("rec", "none") != "none") {
                            // série récurrente → demander la portée (le formulaire reste rempli)
                            scopeAsk = id to "edit"
                        } else {
                            Store.updateEvent(
                                id, selected, newTime.trim(), newName.trim(), newNn, newRec,
                                newRi, newRd.sorted().joinToString(",")
                            )
                            Flash.show("Événement modifié")
                            resetForm(); bump()
                        }
                    }
                }
                if (editingEvent != null) {
                    Spacer(Modifier.height(8.dp))
                    BwButton("Annuler l'édition", ghost = true) { resetForm() }
                }
                } // fin du formulaire (bringIntoViewRequester)
                Spacer(Modifier.height(30.dp))
            }

            /* ----- Calendriers du téléphone : quoi remonter dans le PLAN ----- */
            item {
                Label("Calendriers du téléphone", color = Bw.White)
                Spacer(Modifier.height(6.dp))
                if (!calGranted) {
                    Text(
                        "Google Agenda, Samsung, Outlook… LifeOS peut afficher leurs " +
                            "rendez-vous ici, en lecture seule.",
                        color = Bw.G4, fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    BwButton("Autoriser l'accès aux calendriers") {
                        askCalendar.launch(android.Manifest.permission.READ_CALENDAR)
                    }
                } else if (phoneCals.isEmpty()) {
                    Text(
                        "Aucun calendrier sur ce téléphone.",
                        color = Bw.G4, fontSize = 12.sp
                    )
                } else if (!calPickerOpen) {
                    /* Replié : la liste complète des calendriers du téléphone est longue
                       et ne sert qu'une fois. On n'affiche que le bouton + un rappel. */
                    val n = phoneCals.count { it.id in syncedCals }
                    Text(
                        if (n == 0) "Aucun calendrier externe affiché pour l'instant."
                        else "$n calendrier${if (n > 1) "s" else ""} affiché${if (n > 1) "s" else ""} dans le PLAN.",
                        color = Bw.G4, fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    BwButton(
                        "Ajouter des calendriers externes pour les voir ici (lecture seule)",
                        ghost = n > 0
                    ) { calPickerOpen = true }
                } else {
                    Text(
                        "Coche ceux dont les rendez-vous doivent apparaître ci-dessus.",
                        color = Bw.G4, fontSize = 12.sp, lineHeight = 18.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    phoneCals.forEach { c ->
                        val on = c.id in syncedCals
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    Store.toggleCalendar(c.id)
                                    Flash.show(
                                        if (on) "${'$'}{c.name} masqué" else "${'$'}{c.name} affiché"
                                    )
                                    calVersion++
                                }
                                .padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (on) "■" else "□",
                                color = if (on) Bw.White else Bw.G4, fontSize = 14.sp,
                                modifier = Modifier.width(26.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Text(c.name, color = Bw.White, fontSize = 13.sp)
                                if (c.account.isNotBlank() && c.account != c.name) {
                                    Text(c.account, color = Bw.G4, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    BwButton("Confirmer") { calPickerOpen = false }
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

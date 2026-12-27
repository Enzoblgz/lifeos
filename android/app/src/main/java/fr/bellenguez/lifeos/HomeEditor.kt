package fr.bellenguez.lifeos

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

private val CELL_H = 74.dp

/** Glissement en cours. Partagé : un geste commencé sur l'accueil se termine dans l'éditeur. */
class HomeDragState {
    var key by mutableStateOf<String?>(null)
        private set
    /** Position du doigt, en coordonnées fenêtre. */
    var pointer by mutableStateOf(Offset.Zero)
        private set
    /** Écart entre le doigt et le coin haut-gauche de la tuile saisie. */
    var grab = Offset.Zero
        private set
    var moved by mutableStateOf(false)
        private set
    private var origin = Offset.Zero

    var onDrop: (() -> Unit)? = null

    fun start(key: String, pointer: Offset, grab: Offset, moved: Boolean = false) {
        this.key = key
        this.pointer = pointer
        this.grab = grab
        this.origin = pointer
        this.moved = moved
    }

    fun move(to: Offset, slop: Float) {
        pointer = to
        if (!moved && (to - origin).getDistance() > slop) moved = true
    }

    fun release() {
        if (moved) onDrop?.invoke()
        reset()
    }

    fun reset() {
        key = null
        moved = false
    }
}

private fun slotAt(slots: List<GridSlot>, p: Offset, cellW: Float, cellH: Float): GridSlot? {
    val c = (p.x / cellW).toInt()
    val r = (p.y / cellH).toInt()
    return slots.find { c >= it.c && c < it.c + it.w && r >= it.r && r < it.r + it.h }
}

@Composable
private fun animatedDp(target: Dp): Dp {
    val value by animateDpAsState(
        targetValue = target,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "tile"
    )
    return value
}

/* ===================== Accueil (lecture + appui long) ===================== */

/**
 * La grille telle qu'on la voit au quotidien. Appui long sur un élément : il se soulève et
 * l'éditeur s'ouvre ; relâché sans bouger, `onHold` décide (menu ou simple sélection).
 * Pendant l'édition le contenu n'est pas composé (un widget ne peut vivre qu'à un endroit),
 * mais le nœud reste là pour continuer à recevoir le doigt.
 */
@Composable
fun HomeGridView(
    items: List<JSONObject>,
    editing: Boolean,
    drag: HomeDragState,
    onLift: (String) -> Unit,
    onHold: (JSONObject) -> Unit,
    onEmptyHold: () -> Unit,
    content: @Composable (JSONObject) -> Unit
) {
    val slots = HomeGrid.toSlots(items)
    val rows = slots.maxOfOrNull { it.r + it.h } ?: 1
    val curItems = rememberUpdatedState(items)
    val curEditing = rememberUpdatedState(editing)
    val lift = rememberUpdatedState(onLift)
    val hold = rememberUpdatedState(onHold)
    val emptyHold = rememberUpdatedState(onEmptyHold)
    val haptic = LocalHapticFeedback.current
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }

    BoxWithConstraints(
        Modifier
            .fillMaxWidth()
            .height(CELL_H * rows)
            .onGloballyPositioned { coords[0] = it }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (curEditing.value) return@awaitEachGesture
                    // null = le délai a expiré sans que le doigt bouge ni se lève
                    val early = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial)
                                .changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) break
                        }
                        true
                    }
                    if (early != null) return@awaitEachGesture

                    val cellW = size.width / 4f
                    val cellH = CELL_H.toPx()
                    val slot = slotAt(HomeGrid.toSlots(curItems.value), down.position, cellW, cellH)
                    val item = slot?.let { s -> curItems.value.find { blockKey(it) == s.key } }
                    val where = coords[0]
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)

                    if (slot != null && item != null && where != null) {
                        drag.start(
                            slot.key,
                            where.localToWindow(down.position),
                            down.position - Offset(slot.c * cellW, slot.r * cellH)
                        )
                        lift.value(slot.key)
                    } else {
                        emptyHold.value()
                    }

                    var finished = false
                    try {
                        while (true) {
                            val change = awaitPointerEvent(PointerEventPass.Initial)
                                .changes.firstOrNull { it.id == down.id } ?: break
                            change.consume()
                            if (!change.pressed) {
                                finished = true
                                break
                            }
                            if (item != null && where != null) {
                                drag.move(where.localToWindow(change.position), viewConfiguration.touchSlop)
                            }
                        }
                    } finally {
                        if (item != null && drag.key != null) {
                            when {
                                !finished -> drag.reset()
                                drag.moved -> drag.release()
                                else -> {
                                    drag.reset()
                                    hold.value(item)
                                }
                            }
                        }
                    }
                }
            }
    ) {
        if (!editing) {
            val cellW = maxWidth / 4
            items.forEach { item ->
                val id = blockKey(item)
                key(id) {
                    val s = slots.first { it.key == id }
                    Box(
                        Modifier
                            .offset(x = cellW * s.c, y = CELL_H * s.r)
                            .size(cellW * s.w, CELL_H * s.h)
                            .padding(3.dp)
                            .background(Bw.Black)
                            .border(1.dp, Bw.G3)
                    ) { content(item) }
                }
            }
        }
    }
}

/* ===================== Éditeur plein écran ===================== */

private enum class Touch { TAP, SCROLL, DRAG }

private class Resize(val key: String, val dx: Float, val dy: Float)

@Composable
fun HomeEditor(
    items: List<JSONObject>,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    drag: HomeDragState,
    labelOf: Map<String, String>,
    whitelist: Set<String>,
    widgetHost: AppWidgetHost,
    awm: AppWidgetManager,
    onCommit: (List<JSONObject>) -> Unit,
    onAddApp: () -> Unit,
    onAddFolder: () -> Unit,
    onAddWidget: () -> Unit,
    onDone: () -> Unit
) {
    val slots = remember(items) { HomeGrid.toSlots(items) }
    val curSlots = rememberUpdatedState(slots)
    val curSelected = rememberUpdatedState(selectedKey)
    val select = rememberUpdatedState(onSelect)
    val haptic = LocalHapticFeedback.current
    val scroll = rememberScrollState()

    var gridOrigin by remember { mutableStateOf(Offset.Zero) }
    var rootOrigin by remember { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(Rect.Zero) }
    var gridWidth by remember { mutableFloatStateOf(0f) }
    var resize by remember { mutableStateOf<Resize?>(null) }
    var adding by remember { mutableStateOf(false) }
    // disposition d'avant le dernier retrait, pour « Annuler »
    var undo by remember { mutableStateOf<List<JSONObject>?>(null) }
    var removedWidget by remember { mutableStateOf<Int?>(null) }
    val coords = remember { arrayOfNulls<LayoutCoordinates>(1) }

    val density = LocalDensity.current
    val cellHpx = with(density) { CELL_H.toPx() }
    val cellWpx = gridWidth / 4f

    fun commit(resolved: List<GridSlot>) {
        undo = null
        onCommit(HomeGrid.applySlots(items, resolved))
    }

    // le bloc pointerInput vit plus longtemps qu'une composition : toujours la dernière version
    val latestCommit = rememberUpdatedState<(List<GridSlot>) -> Unit> { commit(it) }

    // l'identifiant d'un widget n'est libéré qu'une fois « Annuler » expiré
    fun releaseWidget() {
        val id = removedWidget ?: return
        removedWidget = null
        if (Store.widgets().none { it.optInt("id") == id }) {
            runCatching { widgetHost.deleteAppWidgetId(id) }
        }
    }
    val release = rememberUpdatedState<() -> Unit> { releaseWidget() }

    fun remove(id: String) {
        releaseWidget()
        val item = items.find { blockKey(it) == id } ?: return
        undo = items
        if (item.optString("type") == "widget") removedWidget = item.optInt("id")
        onSelect(null)
        onCommit(items.filter { blockKey(it) != id })
    }

    /* ----- Cible sous le doigt ----- */
    fun targetCell(): Pair<Int, Int>? {
        val id = drag.key ?: return null
        val slot = slots.find { it.key == id } ?: return null
        if (!drag.moved || cellWpx <= 0f) return null
        val corner = drag.pointer - drag.grab - gridOrigin
        val lastRow = (slots.maxOfOrNull { it.r + it.h } ?: 0) + 4
        return (corner.x / cellWpx).roundToInt().coerceIn(0, 4 - slot.w) to
            (corner.y / cellHpx).roundToInt().coerceIn(0, lastRow)
    }

    val overRemove = drag.key != null && drag.moved && viewport.height > 0f &&
        drag.pointer.y > viewport.bottom
    val target = if (overRemove) null else targetCell()

    // les autres ne bougent qu'après un court arrêt : sinon tout s'agite au passage
    var hover by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    LaunchedEffect(drag.key, target) {
        if (target != null) delay(140)
        hover = target
    }

    SideEffect {
        drag.onDrop = drop@{
            val id = drag.key ?: return@drop
            if (viewport.height > 0f && drag.pointer.y > viewport.bottom) {
                remove(id)
            } else {
                val from = slots.find { it.key == id }
                val to = targetCell()
                if (from != null && to != null) {
                    commit(HomeGrid.resolveMove(slots, id, from.c, from.r, to.first, to.second))
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            drag.onDrop = null
            drag.reset()
            release.value()
        }
    }

    LaunchedEffect(undo) {
        if (undo != null) {
            delay(5000)
            undo = null
            release.value()
        }
    }

    // défilement automatique près des bords
    LaunchedEffect(drag.key) {
        if (drag.key == null) return@LaunchedEffect
        adding = false
        val edge = with(density) { 64.dp.toPx() }
        val step = with(density) { 6.dp.toPx() }
        while (true) {
            withFrameNanos { }
            val y = drag.pointer.y
            if (!drag.moved || y > viewport.bottom) continue
            if (y < viewport.top + edge) scroll.scrollBy(-step)
            else if (y > viewport.bottom - edge) scroll.scrollBy(step)
        }
    }

    /* ----- Aperçu ----- */
    val resizing = resize
    val preview: List<GridSlot> = when {
        resizing != null && cellWpx > 0f -> {
            val s = slots.find { it.key == resizing.key }
            if (s == null) slots else HomeGrid.resolveResize(
                slots, s.key,
                s.w + (resizing.dx / cellWpx).roundToInt(),
                s.h + (resizing.dy / cellHpx).roundToInt()
            )
        }
        drag.key != null && hover != null && !overRemove -> {
            val s = slots.find { it.key == drag.key }
            val to = hover!!
            if (s == null) slots else HomeGrid.resolveMove(slots, s.key, s.c, s.r, to.first, to.second)
        }
        else -> slots
    }
    val previewByKey = preview.associateBy { it.key }

    fun nameOf(item: JSONObject): String = when (item.optString("type")) {
        "app" -> (labelOf[item.optString("pkg")] ?: item.optString("pkg")).lowercase()
        "folder" -> item.optString("name").lowercase()
        "widget" -> awm.getAppWidgetInfo(item.optInt("id"))?.provider?.packageName
            ?.let { labelOf[it] }?.lowercase() ?: "widget"
        else -> "bloc"
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Bw.Black)
            // barrière : rien ne doit traverser vers l'accueil resté dessous
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
            .onGloballyPositioned { rootOrigin = it.positionInWindow() }
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars)
                .padding(horizontal = 28.dp)
        ) {
            /* ----- Tête fixe ----- */
            Row(
                Modifier.fillMaxWidth().padding(vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Label("Modifier l'accueil", color = Bw.White)
                Text(
                    "TERMINÉ",
                    color = Bw.Black, fontSize = 12.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
                    modifier = Modifier
                        .background(Bw.White)
                        .clickable { onDone() }
                        .padding(horizontal = 18.dp, vertical = 10.dp)
                )
            }

            /* ----- Grille ----- */
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .onGloballyPositioned { viewport = it.boundsInWindow() }
                    .verticalScroll(scroll, enabled = drag.key == null && resize == null)
            ) {
                val bottom = preview.maxOfOrNull { it.r + it.h } ?: 0
                val rows = maxOf(bottom + 3, 7)
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .height(CELL_H * rows)
                        .onGloballyPositioned {
                            coords[0] = it
                            gridOrigin = it.positionInWindow()
                            gridWidth = it.size.width.toFloat()
                        }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (drag.key != null) return@awaitEachGesture
                                val cw = size.width / 4f
                                val ch = CELL_H.toPx()
                                val all = curSlots.value

                                // 1. poignée de la tuile sélectionnée
                                val sel = all.find { it.key == curSelected.value }
                                if (sel != null) {
                                    val right = (sel.c + sel.w) * cw
                                    val low = (sel.r + sel.h) * ch
                                    val grip = 44.dp.toPx()
                                    if (down.position.x in (right - grip)..right &&
                                        down.position.y in (low - grip)..low
                                    ) {
                                        down.consume()
                                        var finished = false
                                        try {
                                            while (true) {
                                                val change = awaitPointerEvent(PointerEventPass.Initial)
                                                    .changes.firstOrNull { it.id == down.id } ?: break
                                                change.consume()
                                                if (!change.pressed) {
                                                    finished = true
                                                    break
                                                }
                                                val d = change.position - down.position
                                                resize = Resize(sel.key, d.x, d.y)
                                            }
                                        } finally {
                                            val last = resize
                                            if (finished && last != null) {
                                                latestCommit.value(
                                                    HomeGrid.resolveResize(
                                                        all, sel.key,
                                                        sel.w + (last.dx / cw).roundToInt(),
                                                        sel.h + (last.dy / ch).roundToInt()
                                                    )
                                                )
                                            }
                                            resize = null
                                        }
                                        return@awaitEachGesture
                                    }
                                }

                                val slot = slotAt(all, down.position, cw, ch)
                                var last = down.position
                                // 2. toucher, défilement ou déplacement ? (null = doigt maintenu)
                                val touch = withTimeoutOrNull(120L) {
                                    var result: Touch? = null
                                    while (result == null) {
                                        val change = awaitPointerEvent(PointerEventPass.Initial)
                                            .changes.firstOrNull { it.id == down.id }
                                        if (change == null) {
                                            result = Touch.SCROLL
                                        } else if (!change.pressed) {
                                            result = Touch.TAP
                                        } else {
                                            last = change.position
                                            val d = change.position - down.position
                                            if (d.getDistance() > viewConfiguration.touchSlop) {
                                                result = if (abs(d.y) > abs(d.x) * 1.5f) Touch.SCROLL else Touch.DRAG
                                            }
                                        }
                                    }
                                    result
                                } ?: Touch.DRAG

                                if (touch == Touch.SCROLL) return@awaitEachGesture
                                if (touch == Touch.TAP) {
                                    select.value(if (slot == null || slot.key == curSelected.value) null else slot.key)
                                    return@awaitEachGesture
                                }
                                val where = coords[0]
                                if (slot == null || where == null) return@awaitEachGesture

                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                select.value(slot.key)
                                drag.start(
                                    slot.key,
                                    where.localToWindow(last),
                                    down.position - Offset(slot.c * cw, slot.r * ch),
                                    moved = (last - down.position).getDistance() > viewConfiguration.touchSlop
                                )
                                var finished = false
                                try {
                                    while (true) {
                                        val change = awaitPointerEvent(PointerEventPass.Initial)
                                            .changes.firstOrNull { it.id == down.id } ?: break
                                        change.consume()
                                        if (!change.pressed) {
                                            finished = true
                                            break
                                        }
                                        drag.move(where.localToWindow(change.position), viewConfiguration.touchSlop)
                                    }
                                } finally {
                                    if (finished) drag.release() else drag.reset()
                                }
                            }
                        }
                ) {
                    val cellW = maxWidth / 4

                    // repères de cases
                    for (r in 0 until rows) {
                        for (c in 0 until 4) {
                            Box(
                                Modifier
                                    .offset(x = cellW * c, y = CELL_H * r)
                                    .size(cellW, CELL_H)
                                    .padding(3.dp)
                                    .border(0.5.dp, Bw.G2)
                            )
                        }
                    }

                    items.forEach { item ->
                        val id = blockKey(item)
                        key(id) {
                            val s = previewByKey.getValue(id)
                            val lifted = drag.key == id
                            val selected = selectedKey == id && !lifted
                            val x = animatedDp(cellW * s.c)
                            val y = animatedDp(CELL_H * s.r)
                            val w = animatedDp(cellW * s.w)
                            val h = animatedDp(CELL_H * s.h)
                            Box(
                                Modifier
                                    .zIndex(if (selected) 2f else 1f)
                                    .offset(x = x, y = y)
                                    .size(w, h)
                                    .padding(3.dp)
                                    .background(if (lifted) Bw.G2 else Bw.Black)
                                    .border(if (selected) 2.dp else 1.dp, if (selected) Bw.White else Bw.G4)
                            ) {
                                Box(Modifier.fillMaxSize().alpha(if (lifted) 0f else 1f)) {
                                    BlockContent(
                                        item = item,
                                        isEditMode = true,
                                        onLaunch = {},
                                        onOpenFolder = {},
                                        onLongClick = {},
                                        widgetHost = widgetHost,
                                        awm = awm,
                                        labelOf = labelOf,
                                        whitelist = whitelist
                                    )
                                }
                                // bouclier : un widget ne doit rien recevoir pendant l'édition
                                Box(
                                    Modifier
                                        .fillMaxSize()
                                        .pointerInput(Unit) {
                                            awaitPointerEventScope { while (true) awaitPointerEvent() }
                                        }
                                )
                                if (selected) {
                                    Box(
                                        Modifier
                                            .align(Alignment.BottomEnd)
                                            .size(24.dp)
                                            .background(Bw.White),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text("⤡", color = Bw.Black, fontSize = 14.sp, fontWeight = FontWeight.Black)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            /* ----- Annuler ----- */
            val previous = undo
            if (previous != null && drag.key == null) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .background(Bw.G2)
                        .clickable {
                            removedWidget = null
                            undo = null
                            onCommit(previous)
                        }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Élément retiré", color = Bw.G5, fontSize = 12.sp)
                    Text("ANNULER", color = Bw.White, fontSize = 12.sp, fontWeight = FontWeight.Black)
                }
            }

            /* ----- Pied : retirer pendant un glissement, sinon actions ----- */
            Spacer(Modifier.height(8.dp))
            val selectedItem = items.find { blockKey(it) == selectedKey }
            if (drag.key != null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .background(if (overRemove) Bw.White else Bw.Black)
                        .border(1.dp, Bw.G4),
                    contentAlignment = Alignment.Center
                ) {
                    BarText("✕ GLISSE ICI POUR RETIRER", if (overRemove) Bw.Black else Bw.G5)
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().height(56.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val action = Modifier.weight(1f).border(1.dp, Bw.G3)
                    if (adding) {
                        BarButton("APP", action) { adding = false; onSelect(null); onAddApp() }
                        BarButton("DOSSIER", action) { adding = false; onSelect(null); onAddFolder() }
                        BarButton("WIDGET", action) { adding = false; onSelect(null); onAddWidget() }
                        BarButton("✕", action) { adding = false }
                    } else {
                        BarButton("+ AJOUTER", action) { adding = true }
                        if (selectedItem != null) {
                            BarButton("RETIRER", action) { remove(blockKey(selectedItem)) }
                        }
                    }
                }
            }
            Text(
                if (selectedItem != null) {
                    "${nameOf(selectedItem)} · ${selectedItem.optInt("w", 1)}×${selectedItem.optInt("h", 1)} · tire le coin blanc pour redimensionner"
                } else {
                    "Glisse pour déplacer · touche pour sélectionner"
                },
                color = Bw.G4, fontSize = 10.sp, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )
        }

        /* ----- Tuile soulevée, au-dessus de tout ----- */
        val liftedItem = items.find { blockKey(it) == drag.key }
        val liftedSlot = slots.find { it.key == drag.key }
        if (liftedItem != null && liftedSlot != null && cellWpx > 0f) {
            val corner = drag.pointer - drag.grab - rootOrigin
            val w = with(density) { (cellWpx * liftedSlot.w).toDp() }
            Box(
                Modifier
                    .offset { IntOffset(corner.x.roundToInt(), corner.y.roundToInt()) }
                    .size(w, CELL_H * liftedSlot.h)
                    .alpha(0.92f)
                    .background(Bw.G2)
                    .border(2.dp, Bw.White),
                contentAlignment = Alignment.Center
            ) {
                BarText(nameOf(liftedItem).uppercase(), Bw.White)
            }
        }
    }
}

@Composable
private fun BarText(text: String, color: androidx.compose.ui.graphics.Color) {
    Text(
        text,
        color = color, fontSize = 11.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp,
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis
    )
}

@Composable
private fun BarButton(text: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(56.dp).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) {
        BarText(text, Bw.White)
    }
}

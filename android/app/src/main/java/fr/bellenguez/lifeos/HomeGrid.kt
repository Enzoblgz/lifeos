package fr.bellenguez.lifeos

import org.json.JSONObject

data class GridSlot(
    val key: String,
    val c: Int,
    val r: Int,
    val w: Int,
    val h: Int
)

/**
 * Moteur de disposition de la grille d'accueil (4 colonnes).
 * Gère les collisions et la poussée des éléments façon iPhone sans jamais
 * superposer deux blocs.
 */
object HomeGrid {
    const val COLS = 4

    fun toSlots(items: List<JSONObject>): List<GridSlot> =
        items.map { item ->
            val w = item.optInt("w", 1).coerceIn(1, COLS)
            val h = item.optInt("h", 1).coerceIn(1, 8)
            val c = item.optInt("c", 0).coerceIn(0, COLS - w)
            val r = item.optInt("r", 0).coerceAtLeast(0)
            GridSlot(blockKey(item), c, r, w, h)
        }

    fun applySlots(items: List<JSONObject>, slots: List<GridSlot>): List<JSONObject> {
        val byKey = slots.associateBy { it.key }
        return items.map { item ->
            val copy = JSONObject(item.toString())
            val slot = byKey[blockKey(item)]
            if (slot != null) {
                copy.put("c", slot.c)
                    .put("r", slot.r)
                    .put("w", slot.w)
                    .put("h", slot.h)
            }
            copy
        }
    }

    fun overlaps(a: GridSlot, b: GridSlot): Boolean =
        a.c < b.c + b.w && b.c < a.c + a.w && a.r < b.r + b.h && b.r < a.r + a.h

    fun findFirstFree(
        placed: List<GridSlot>,
        w: Int,
        h: Int,
        startR: Int = 0,
        startC: Int = 0
    ): Pair<Int, Int> {
        val clampedW = w.coerceIn(1, COLS)
        val clampedH = h.coerceIn(1, 8)
        val maxR = (placed.maxOfOrNull { it.r + it.h } ?: 0) + 6
        val r0 = startR.coerceAtLeast(0)
        for (r in r0..maxR) {
            val cFrom = if (r == r0) startC.coerceIn(0, COLS - clampedW) else 0
            for (c in cFrom..(COLS - clampedW)) {
                val cand = GridSlot("", c, r, clampedW, clampedH)
                if (placed.none { overlaps(it, cand) }) return c to r
            }
        }
        return 0 to maxR
    }

    /**
     * Déplace un élément. Les trous sont permis : rien n'est jamais tassé tout seul.
     * 1. emplacement libre : seul l'élément déplacé bouge ;
     * 2. éléments d'une ligne de haut et de même largeur : ils se décalent d'un cran,
     *    façon iPhone, jusqu'au premier trou (la place quittée en est un) ;
     * 3. sinon : échange avec la place quittée, ou poussée vers le bas, colonne conservée.
     * Toujours calculer depuis la disposition d'avant le geste (pas depuis l'aperçu).
     */
    fun resolveMove(
        baseSlots: List<GridSlot>,
        activeKey: String,
        startC: Int,
        startR: Int,
        targetC: Int,
        targetR: Int
    ): List<GridSlot> {
        val active = baseSlots.find { it.key == activeKey } ?: return baseSlots
        val c = targetC.coerceIn(0, COLS - active.w)
        val r = targetR.coerceAtLeast(0)
        if (c == startC && r == startR) return baseSlots

        val others = baseSlots.filter { it.key != activeKey }
        val moved = active.copy(c = c, r = r)
        if (others.none { overlaps(it, moved) }) return ordered(others + moved)

        ripple(others, active, c, r)?.let { return ordered(it) }

        val hit = others.filter { overlaps(it, moved) }
        if (hit.size == 1) {
            val swapped = hit[0].copy(c = startC.coerceIn(0, COLS - hit[0].w), r = startR)
            val rest = others.filter { it.key != swapped.key }
            if (!overlaps(swapped, moved) && rest.none { overlaps(it, swapped) }) {
                return ordered(rest + moved + swapped)
            }
        }
        return ordered(pushDown(moved, others))
    }

    /** Décalage d'un cran entre éléments de même largeur ; null si ça ne s'applique pas. */
    private fun ripple(others: List<GridSlot>, active: GridSlot, targetC: Int, targetR: Int): List<GridSlot>? {
        val w = active.w
        if (active.h != 1 || COLS % w != 0 || active.c % w != 0) return null
        val perRow = COLS / w
        // entre deux colonnes : on vise la colonne alignée la plus proche
        val column = ((targetC + w / 2) / w).coerceIn(0, perRow - 1)
        val from = active.r * perRow + active.c / w
        val to = targetR * perRow + column

        val peers = others.filter { it.h == 1 && it.w == w && it.c % w == 0 }
        val obstacles = others - peers.toSet()
        fun blocked(i: Int): Boolean {
            val cell = GridSlot("", (i % perRow) * w, i / perRow, w, 1)
            return obstacles.any { overlaps(it, cell) }
        }
        if (blocked(to)) return null

        val occupant = peers.associateBy { it.r * perRow + it.c / w }.toMutableMap()
        if (to in occupant) {
            // on cherche le trou du côté d'où l'on vient
            val step = if (from < to) -1 else 1
            var hole = to
            while (hole >= 0 && (blocked(hole) || hole in occupant)) hole += step
            if (hole < 0) return null
            var free = hole
            var i = hole - step
            while (true) {
                if (!blocked(i)) {
                    occupant.remove(i)?.let { occupant[free] = it }
                    free = i
                }
                if (i == to) break
                i -= step
            }
        }
        val shifted = occupant.map { (i, s) -> s.copy(c = (i % perRow) * w, r = i / perRow) }
        return obstacles + shifted + active.copy(c = column * w, r = targetR)
    }

    /** L'élément actif reste où il est ; ceux qui le touchent descendent, en cascade. */
    private fun pushDown(active: GridSlot, others: List<GridSlot>): List<GridSlot> {
        val placed = mutableListOf(active)
        for (o in ordered(others)) {
            var cand = o
            while (placed.any { overlaps(it, cand) }) cand = cand.copy(r = cand.r + 1)
            placed.add(cand)
        }
        return placed
    }

    private fun ordered(slots: List<GridSlot>): List<GridSlot> =
        slots.sortedWith(compareBy<GridSlot>({ it.r }, { it.c }))

    /** Redimensionne un élément et pousse vers le bas ceux qui entrent en collision. */
    fun resolveResize(
        baseSlots: List<GridSlot>,
        activeKey: String,
        newW: Int,
        newH: Int
    ): List<GridSlot> {
        val active = baseSlots.find { it.key == activeKey } ?: return baseSlots
        val w = newW.coerceIn(1, COLS - active.c)
        val h = newH.coerceIn(1, 8)
        if (w == active.w && h == active.h) return baseSlots
        return ordered(pushDown(active.copy(w = w, h = h), baseSlots.filter { it.key != activeKey }))
    }

    /** Ajustement pas-à-pas sans chevauchement. */
    fun resolveAdjust(
        baseSlots: List<GridSlot>,
        activeKey: String,
        dc: Int,
        dr: Int,
        dw: Int,
        dh: Int
    ): List<GridSlot> {
        val cur = baseSlots.find { it.key == activeKey } ?: return baseSlots
        if (dw == 0 && dh == 0) {
            return resolveMove(baseSlots, activeKey, cur.c, cur.r, cur.c + dc, cur.r + dr)
        }
        return resolveResize(baseSlots, activeKey, cur.w + dw, cur.h + dh)
    }

    /** Réduit les trous vides entre les éléments tout en gardant l'ordre de lecture. */
    fun compact(slots: List<GridSlot>): List<GridSlot> {
        val sorted = slots.sortedWith(compareBy<GridSlot>({ it.r }, { it.c }))
        val placed = mutableListOf<GridSlot>()
        for (s in sorted) {
            val (fc, fr) = findFirstFree(placed, s.w, s.h, 0, 0)
            placed.add(s.copy(c = fc, r = fr))
        }
        return placed
    }

    /** Supprime d'éventuels chevauchements préexistants. */
    fun sanitize(slots: List<GridSlot>): List<GridSlot> {
        val sorted = slots.sortedWith(compareBy<GridSlot>({ it.r }, { it.c }))
        val placed = mutableListOf<GridSlot>()
        for (s in sorted) {
            if (placed.none { overlaps(it, s) }) {
                placed.add(s)
            } else {
                val (fc, fr) = findFirstFree(placed, s.w, s.h, s.r, s.c)
                placed.add(s.copy(c = fc, r = fr))
            }
        }
        return placed
    }
}

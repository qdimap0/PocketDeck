package io.github.qdimap0.pocketdeck.desk

import kotlin.math.abs

/** Smallest and largest size (in cells) a tile may have; content is laid out for every size in between. */
data class SizeLimits(val minW: Int, val minH: Int, val maxW: Int, val maxH: Int) {
    fun clampW(w: Int, cols: Int) = w.coerceIn(minW, maxW.coerceAtMost(cols).coerceAtLeast(minW))
    fun clampH(h: Int, rows: Int) = h.coerceIn(minH, maxH.coerceAtMost(rows).coerceAtLeast(minH))
    fun allows(w: Int, h: Int) = w in minW..maxW && h in minH..maxH
}

/** Size range per tile kind. A Smart Stack takes the strictest minimum of its items. */
fun Tile.sizeLimits(): SizeLimits = when (type) {
    "button" -> SizeLimits(1, 1, 3, 3)
    "toggle" -> SizeLimits(1, 1, 2, 2)
    "volume" -> if (volumeTarget == "apps") SizeLimits(2, 1, 8, 6) else SizeLimits(1, 1, 4, 3)
    "stack" -> items.map { it.sizeLimits() }.fold(SizeLimits(1, 1, 4, 3)) { a, b ->
        val minW = maxOf(a.minW, b.minW)
        val minH = maxOf(a.minH, b.minH)
        SizeLimits(minW, minH, maxOf(a.maxW, minW), maxOf(a.maxH, minH))
    }
    "info" -> when (info) {
        "clock" -> SizeLimits(1, 1, 4, 2)
        "lyrics" -> SizeLimits(2, 2, 8, 6)
        "sessions" -> SizeLimits(2, 2, 5, 4)
        "procs" -> SizeLimits(2, 2, 5, 4)
        "claude" -> SizeLimits(1, 1, 3, 2)
        "cpu", "gpu", "ram" -> SizeLimits(1, 1, 4, 2)
        "net", "phone", "headset", "mouse", "battery" -> SizeLimits(1, 1, 2, 2)
        "command" -> SizeLimits(1, 1, 4, 2)
        else -> SizeLimits(1, 1, 4, 3)
    }
    else -> SizeLimits(1, 1, 4, 3)
}

/** Sizes offered as the fallback choice in tile settings, within limits and the page. */
fun Tile.sizeChoices(cols: Int, rows: Int): List<Pair<Int, Int>> {
    val l = sizeLimits()
    val out = ArrayList<Pair<Int, Int>>()
    for (h in l.minH..minOf(l.maxH, rows)) for (w in l.minW..minOf(l.maxW, cols)) out += w to h
    return out
}

/**
 * Puts tile [id] at (x, y) with size w×h and moves the tiles it now covers out of the way,
 * like icons on a phone home screen: each displaced tile goes to the nearest free spot, preferring
 * below and to the right. Tiles that aren't hit stay where they are.
 * Returns null when the target is outside the page or the displaced tiles don't fit anywhere.
 */
fun reflow(page: Page, id: String, x: Int, y: Int, w: Int, h: Int): Page? {
    val t = page.tiles.firstOrNull { it.id == id } ?: return null
    if (x < 0 || y < 0 || w < 1 || h < 1 || x + w > page.cols || y + h > page.rows) return null
    val target = t.copy(x = x, y = y, w = w, h = h)
    val others = page.tiles.filter { it.id != id }
    val (hit, keep) = others.partition { it.overlaps(target) }
    if (hit.isEmpty()) return page.copy(tiles = page.tiles.map { if (it.id == id) target else it })

    val placed = ArrayList<Tile>(keep).apply { add(target) }
    val moved = HashMap<String, Tile>()
    // Bigger tiles first: they are the hardest to fit.
    for (d in hit.sortedWith(compareByDescending<Tile> { it.w * it.h }.thenBy { it.y }.thenBy { it.x })) {
        var best: Tile? = null
        var bestScore = Int.MAX_VALUE
        for (cy in 0..page.rows - d.h) for (cx in 0..page.cols - d.w) {
            val c = d.copy(x = cx, y = cy)
            if (placed.any { it.overlaps(c) }) continue
            val dx = cx - d.x
            val dy = cy - d.y
            // Distance, then a small penalty for moving up or left (phone-like: things flow forward).
            val score = (abs(dx) + abs(dy)) * 4 + (if (dy < 0) 2 else 0) + (if (dx < 0) 1 else 0)
            if (score < bestScore) { bestScore = score; best = c }
        }
        val b = best ?: return null
        placed += b
        moved[d.id] = b
    }
    return page.copy(tiles = page.tiles.map { when (it.id) { id -> target; in moved -> moved.getValue(it.id); else -> it } })
}

package io.github.qdimap0.pocketdeck.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GridLayoutTest {
    private fun t(id: String, x: Int, y: Int, w: Int = 1, h: Int = 1, type: String = "button", info: String? = null) =
        Tile(id, x, y, w, h, type, id, info = info)

    private fun page(vararg tiles: Tile, cols: Int = 5, rows: Int = 3) = Page("p", "P", cols, rows, tiles.toList())

    private fun Page.at(id: String) = tiles.first { it.id == id }.let { Triple(it.x, it.y, it.w to it.h) }

    private fun assertNoOverlaps(p: Page) {
        for (a in p.tiles) for (b in p.tiles) if (a.id != b.id) assertTrue("${a.id} overlaps ${b.id}", !a.overlaps(b))
        for (a in p.tiles) assertTrue("${a.id} outside", a.x >= 0 && a.y >= 0 && a.x + a.w <= p.cols && a.y + a.h <= p.rows)
    }

    @Test fun growIntoFreeSpace() {
        val r = reflow(page(t("a", 0, 0), t("b", 4, 2)), "a", 0, 0, 2, 2)!!
        assertEquals(Triple(0, 0, 2 to 2), r.at("a"))
        assertEquals(Triple(4, 2, 1 to 1), r.at("b"))
    }

    @Test fun neighbourMakesRoom() {
        val r = reflow(page(t("a", 0, 0), t("b", 1, 0)), "a", 0, 0, 2, 1)!!
        assertEquals(Triple(0, 0, 2 to 1), r.at("a"))
        assertNoOverlaps(r)
        // b moved to the nearest free cell, not up/left of itself
        val (bx, by, _) = r.at("b")
        assertTrue(bx >= 1 || by >= 1)
    }

    @Test fun untouchedTilesStay() {
        val r = reflow(page(t("a", 0, 0), t("b", 1, 0), t("c", 4, 0)), "a", 0, 0, 2, 1)!!
        assertEquals(Triple(4, 0, 1 to 1), r.at("c"))
    }

    @Test fun noRoomReturnsNull() {
        val full = (0 until 3).flatMap { y -> (0 until 5).map { x -> t("t$x$y", x, y) } }
        assertNull(reflow(Page("p", "P", 5, 3, full), "t00", 0, 0, 2, 1))
    }

    @Test fun outsidePageReturnsNull() {
        assertNull(reflow(page(t("a", 4, 0)), "a", 4, 0, 2, 1))
    }

    @Test fun moveSwapsIntoFreeSpot() {
        val r = reflow(page(t("a", 0, 0), t("b", 2, 0)), "a", 2, 0, 1, 1)
        assertNotNull(r)
        assertNoOverlaps(r!!)
        assertEquals(Triple(2, 0, 1 to 1), r.at("a"))
    }

    @Test fun bigTileDisplacesSeveral() {
        val r = reflow(page(t("a", 0, 0), t("b", 1, 0), t("c", 0, 1), t("d", 1, 1)), "a", 0, 0, 2, 2)!!
        assertNoOverlaps(r)
        assertEquals(4, r.tiles.size)
    }

    @Test fun limitsPerType() {
        assertEquals(SizeLimits(2, 2, 8, 6), t("l", 0, 0, type = "info", info = "lyrics").sizeLimits())
        assertEquals(1, t("c", 0, 0, type = "info", info = "clock").sizeLimits().minW)
        val mixer = Tile("m", 0, 0, 2, 1, "volume", "", volumeTarget = "apps")
        assertEquals(2, mixer.sizeLimits().minW)
        val stack = Tile("s", 0, 0, 2, 2, "stack", "", items = listOf(t("x", 0, 0, type = "info", info = "sessions")))
        assertEquals(2, stack.sizeLimits().minW)
        assertEquals(2, stack.sizeLimits().minH)
    }

    @Test fun choicesRespectPage() {
        val c = t("c", 0, 0, type = "info", info = "clock").sizeChoices(3, 1)
        assertTrue(c.all { (w, h) -> w <= 3 && h <= 1 })
        assertTrue(1 to 1 in c && 3 to 1 in c)
    }
}

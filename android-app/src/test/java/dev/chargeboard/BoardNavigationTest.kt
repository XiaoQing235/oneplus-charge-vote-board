package dev.chargeboard

import dev.chargeboard.ui.BoardPage
import org.junit.Assert.*
import org.junit.Test

class BoardNavigationTest {
    @Test fun searchSupportsCombinedChineseAndTechnicalNames() {
        assertTrue(BoardPage.Curves.matches("  ufcs   矩阵  "))
        assertTrue(BoardPage.Path.matches("PLC 旁路"))
        assertTrue(BoardPage.Nodes.matches("自定义通道"))
        assertFalse(BoardPage.Limit.matches("开机"))
    }

    @Test fun everyDetailIsReachableByTitle() {
        val entries = BoardPage.destinations
        assertEquals(entries.size, entries.map { it.title }.distinct().size)
        assertTrue(entries.all { it.matches(it.title) })
        assertTrue(BoardPage.tabs.none { it in entries })
        assertFalse(BoardPage.Search in entries)
    }
}

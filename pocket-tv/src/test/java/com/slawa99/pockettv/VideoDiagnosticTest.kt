package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class VideoDiagnosticTest {
    private val saved = VideoRun("session-1", "catalog", "ALT", true, listOf("ALT"), 1L,
        rows = listOf(VideoMark("ALT", "pass", 9431)), nativeTv = true,
        phase = "stopped", message = "Сохранён внешний выбор.")

    @Test fun previousRunNeverLeaksIntoNewScan() {
        for (sameNetwork in listOf(true, false)) {
            val text = videoDiagnostic(saved, null, matches = false, current = sameNetwork)
            assertTrue(text.contains("Видеотест: нет результатов для текущего подбора"))
            assertFalse(text.contains("Сохранён внешний выбор"))
            assertFalse(text.contains("9431"))
            assertFalse(text.contains("Результат относится"))
        }
    }

    @Test fun matchingReceiptKeepsItsMeasurementsAndNetworkFlag() {
        val text = videoDiagnostic(saved, null, matches = true, current = true)
        assertTrue(text.contains("Сессия видеотеста: session-1"))
        assertTrue(text.contains("Видеотест: stopped · проверено 1/1"))
        assertTrue(text.contains("Результат относится к этой загрузке и сети: true"))
        assertTrue(text.contains("9431 мс"))
        assertTrue(videoDiagnostic(saved, null, true, false).contains("Сохранённый видеотест"))
    }

    @Test fun showUnfinishedRestoreEvenWhenReceiptHasChanged() {
        val text = videoDiagnostic(saved.copy(phase = "recover"), null, false, false)
        assertTrue(text.contains("Видеотест: recover"))
        assertTrue(text.contains("не связана с текущим сетевым подбором"))
    }

    @Test fun activeRepairIsReportedOnlyOnce() {
        val repair = saved.copy(phase = "playing", repair = true, catalogOnly = true, directSession = "session-1")
        val text = videoDiagnostic(repair, repair, matches = true, current = true)
        assertTrue(text.contains("Последнее отдельное восстановление YouTube: playing"))
        assertEquals(1, text.lines().count { "9431 мс" in it })
    }
}

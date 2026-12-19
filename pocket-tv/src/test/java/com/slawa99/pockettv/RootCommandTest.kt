package com.slawa99.pockettv

import org.junit.Assert.*
import org.junit.Test

class RootCommandTest {
    private fun shell() = RootCommand { ProcessBuilder("/bin/sh", "-c", it).redirectErrorStream(true).start() }

    @Test fun videoOnlyAcceptsOneStandaloneConfirmationForTheRequestedAction() {
        for (bad in listOf("", "Select strategy name: @@VIDEO ready", "@@VIDEO committed",
                "@@VIDEO ready\n@@VIDEO ready", "@@VIDEO ready!")) {
            val e = assertThrows(RootCommandFailure::class.java) { videoReply("try", "2alt2", bad) }
            assertTrue(e.diagnostic.contains("2alt2"))
        }
        assertEquals("ready", videoReply("try", "2alt2", "@@VIDEO ready\n"))
        assertEquals("no_service", videoReply("try", "2alt2", "Pocket: failure\n@@VIDEO no_service\n"))
        assertEquals("restored", videoReply("restore-on", "2alt2", "@@VIDEO restored"))
        assertEquals("committed", videoReply("commit", "2alt2", "@@VIDEO committed"))
    }

    @Test fun moduleContentionHasAnExitCodeIndependentOfItsTranslation() {
        for (code in listOf(75,7)) {
            val e = assertThrows(RootCommandFailure::class.java) {
                shell().run("printf wait; exit $code", "video-transition", 2)
            }
            assertEquals("wait", e.message)
            assertEquals(code, e.exitCode)
            assertFalse(e.timedOut)
        }
    }

    @Test fun missingVideoReplyIsNotAnExitOrAConfirmedSwitch() {
        val e = assertThrows(RootCommandFailure::class.java) {
            shell().run("printf '@@VIDEO_PHASE restart\\n'; exec sleep 10", "video-transition", 1)
        }
        assertNull(e.exitCode)
        assertTrue(e.timedOut)
        assertTrue(e.diagnostic.contains("@@VIDEO_PHASE restart"))
        assertFalse(e.message!!.contains("Magisk"))
        assertThrows(RootCommandFailure::class.java) { videoReply("try", "ALT", e.diagnostic) }
        val log = "@@VIDEO_WAIT readiness\n@@VIDEO_WAIT_SECONDS 4\n@@VIDEO restored"
        assertEquals("restored", videoReply("restore-on", "ALT", log))
        assertTrue(videoWaitDetails(log)!!.contains("4 с"))
        assertNull(videoWaitDetails(log.replace("4", "31")))
        assertNull(videoWaitDetails(log.replace("readiness", "unknown")))
        assertNull(videoWaitDetails("$log\n$log"))
    }

    @Test fun nonInteractiveCommandsReceiveEofBeforeWaitingForExit() {
        // An open stdin pipe used to leave this command waiting until timeout.
        assertEquals("finished", shell().run("cat >/dev/null; printf finished", "state", 2))
    }

    @Test fun timeoutKeepsLastConfirmedPhaseAndPartialOutput() {
        val error = assertThrows(RootCommandFailure::class.java) {
            shell().run("printf '@@PHASE root\\n@@PHASE catalog\\n@@VERSION v72\\n'; exec sleep 10", "state", 1)
        }
        assertNull(error.exitCode)
        assertTrue(error.message!!.contains("чтение каталога стратегий"))
        assertFalse(error.message!!.contains("Проверьте запрос разрешения"))
        assertTrue(error.diagnostic.contains("@@VERSION v72"))
        assertFalse(error.message!!.contains("@@VERSION"))
    }

    @Test fun noRootResponseAndFailedBridgeRemainDistinct() {
        val noReply = RootCommand.timeoutMessage("state", 25, "")
        assertTrue(noReply.contains("ожидание запуска root-команды"))
        val error = assertThrows(RootCommandFailure::class.java) {
            shell().run("printf '@@PHASE service\\nНе удалось прочитать процессы\\n'; exit 7", "state", 2)
        }
        assertEquals("Не удалось прочитать процессы", error.message)
        assertTrue(error.diagnostic.contains("exit: 7"))
        assertTrue(error.diagnostic.contains("@@PHASE service"))
    }
}

package com.clusternav.core

import com.clusternav.core.diagnostics.DiagnosticsLog
import com.clusternav.core.domain.ManualClock
import com.clusternav.core.protocol.GeneralStatusProfile
import com.clusternav.core.session.SessionCoordinator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CodeReviewATests {

    @Test
    fun diagnosticsLogIsThreadSafeAndIncrementsRevisionOnRecordAndClear() {
        val log = DiagnosticsLog(capacity = 500)
        val clock = ManualClock()
        val initialRev = log.revision.value

        val threads = 4
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        try {
            repeat(threads) { t ->
                pool.submit {
                    try {
                        repeat(perThread) { i ->
                            log.record(DiagnosticsLog.Event.GpsGap(t * 1000 + i), clock.now)
                            if (i % 10 == 0) {
                                log.entries.size
                                log.export("1.0", "valhalla", "Android 16")
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }
            }
            assertTrue(latch.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(threads * perThread, log.entries.size)
        assertTrue(log.revision.value > initialRev)
        val revBeforeClear = log.revision.value
        log.removeAll()
        assertEquals(0, log.entries.size)
        assertTrue(log.revision.value > revBeforeClear)
    }

    @Test
    fun sessionCoordinatorIsolatesStatusPauseReasonsAndPublishesStatusProfileFlow() {
        val clock = ManualClock()
        val coordinator = SessionCoordinator(clock)
        assertEquals(null, coordinator.statusProfileFlow.value)

        coordinator.statusProfile = GeneralStatusProfile.LEGACY_55
        assertEquals(GeneralStatusProfile.LEGACY_55, coordinator.statusProfileFlow.value)

        coordinator.setStatusPaused("call", true)
        coordinator.setStatusPaused("bt_console", true)
        assertTrue(coordinator.statusPaused)

        coordinator.setStatusPaused("bt_console", false)
        assertTrue(coordinator.statusPaused, "Clearing console pause must not clear active call pause")

        coordinator.setStatusPaused("call", false)
        assertFalse(coordinator.statusPaused)
    }
}

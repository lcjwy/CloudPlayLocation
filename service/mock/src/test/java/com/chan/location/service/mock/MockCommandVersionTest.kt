package com.chan.location.service.mock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MockCommandVersionTest {
    @Test
    fun stopRejectsRestorationBeforePersistedRequestedFlagChanges() {
        val commands = MockCommandVersion()
        val persistedRequested = true
        val queuedRestoreVersion = commands.currentVersion
        assertTrue(persistedRequested && commands.canStart(queuedRestoreVersion))

        val stopVersion = commands.stop()

        assertFalse(persistedRequested && commands.canStart(queuedRestoreVersion))
        assertFalse(persistedRequested && commands.canStart(stopVersion))
        // 停止清理仍要执行，而停止版本本身绝不能被用来启动服务。
        assertTrue(commands.matches(stopVersion))
    }

    @Test
    fun newerStartInvalidatesAlreadyQueuedStartIntent() {
        val commands = MockCommandVersion()
        val queuedIntentVersion = commands.start()
        val latestIntentVersion = commands.start()

        assertFalse(commands.canStart(queuedIntentVersion))
        assertFalse(commands.matches(queuedIntentVersion))
        assertTrue(commands.canStart(latestIntentVersion))
    }

    @Test
    fun explicitStartAfterStopAllowsOnlyTheNewStart() {
        val commands = MockCommandVersion()
        val oldStart = commands.start()
        val oldStop = commands.stop()
        val newStart = commands.start()

        assertFalse(commands.canStart(oldStart))
        assertFalse(commands.matches(oldStop))
        assertFalse(commands.canStart(oldStop))
        assertTrue(commands.canStart(newStart))
    }

    @Test
    fun repeatedStopsNeverEnableStartingAndOnlyLatestCleanupMatches() {
        val commands = MockCommandVersion()
        val firstStop = commands.stop()
        val secondStop = commands.stop()
        val thirdStop = commands.stop()

        assertFalse(commands.matches(firstStop))
        assertFalse(commands.matches(secondStop))
        assertTrue(commands.matches(thirdStop))
        assertFalse(commands.canStart(firstStop))
        assertFalse(commands.canStart(secondStop))
        assertFalse(commands.canStart(thirdStop))
    }

    @Test
    fun concurrentCommandsHaveUniqueVersionsAndOnlyFinalCommandCanRemainValid() {
        val commands = MockCommandVersion()
        val executor = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val futures =
                (0 until 200).map { index ->
                    executor.submit<Pair<Long, Boolean>> {
                        start.await()
                        val allowsStart = index % 2 == 0
                        val version = if (allowsStart) commands.start() else commands.stop()
                        version to allowsStart
                    }
                }
            start.countDown()
            val completed = futures.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(completed.size, completed.map { it.first }.toSet().size)
            val latest = completed.single { commands.matches(it.first) }
            assertEquals(completed.maxOf { it.first }, latest.first)
            val acceptedStarts = completed.filter { commands.canStart(it.first) }
            assertEquals(if (latest.second) listOf(latest) else emptyList(), acceptedStarts)

            val finalStop = commands.stop()
            assertTrue(commands.matches(finalStop))
            assertFalse(commands.canStart(finalStop))
            assertTrue(completed.none { commands.canStart(it.first) || commands.matches(it.first) })
        } finally {
            start.countDown()
            executor.shutdownNow()
        }
    }
}

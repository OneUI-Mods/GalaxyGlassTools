package net.ryuya_dev.galaxyglass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UnlockStartupTest {
    private var unlocked = false
    private var readyCount = 0
    private var unsubscribeCount = 0
    private lateinit var notifyUnlock: () -> Unit

    private fun start(): () -> Unit = UnlockStartup(
        isUnlocked = { unlocked },
        subscribe = { check ->
            notifyUnlock = check
            { unsubscribeCount++ }
        },
    ).run { readyCount++ }

    @Test
    fun cancellationUnsubscribesOnceAndIgnoresLateUnlock() {
        val cancel = start()
        cancel()
        cancel()
        assertEquals(1, unsubscribeCount)
        unlocked = true
        notifyUnlock()
        assertEquals(0, readyCount)
        assertEquals(1, unsubscribeCount)
    }

    @Test
    fun cancellationAfterUnlockDoesNotUnsubscribeAgain() {
        val cancel = start()
        unlocked = true
        notifyUnlock()
        cancel()
        notifyUnlock()
        assertEquals(1, readyCount)
        assertEquals(1, unsubscribeCount)
    }

    @Test
    fun alreadyUnlockedRunsImmediatelyWithoutSubscribing() {
        unlocked = true
        val cancel = start()
        assertEquals(1, readyCount)
        assertFalse(::notifyUnlock.isInitialized)
        cancel()
        assertEquals(1, readyCount)
        assertEquals(0, unsubscribeCount)
    }

    @Test
    fun synchronousUnlockDuringRegistrationDisposesReturnedSubscriptionOnce() {
        val cancel = UnlockStartup(
            isUnlocked = { unlocked },
            subscribe = { check ->
                unlocked = true
                check()
                val unsubscribe: () -> Unit = { unsubscribeCount++ }
                unsubscribe
            },
        ).run { readyCount++ }
        cancel()
        assertEquals(1, readyCount)
        assertEquals(1, unsubscribeCount)
    }
}

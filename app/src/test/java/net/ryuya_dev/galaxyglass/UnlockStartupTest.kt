package net.ryuya_dev.galaxyglass

import dev.ryuya.xposedkit.CancelHandle
import dev.ryuya.xposedkit.UnlockGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class UnlockStartupTest {
    private var unlocked = false
    private var readyCount = 0
    private var unsubscribeCount = 0
    private lateinit var notifyUnlock: () -> Unit

    private fun start(): CancelHandle = UnlockGate.run(
        isUnlocked = { unlocked },
        subscribe = { check ->
            notifyUnlock = check
            CancelHandle { unsubscribeCount++ }
        },
        onUnlocked = { readyCount++ },
    )

    @Test
    fun cancellationUnsubscribesOnceAndIgnoresLateUnlock() {
        val handle = start()
        handle.cancel()
        handle.cancel()
        assertEquals(1, unsubscribeCount)
        unlocked = true
        notifyUnlock()
        assertEquals(0, readyCount)
        assertEquals(1, unsubscribeCount)
    }

    @Test
    fun cancellationAfterUnlockDoesNotUnsubscribeAgain() {
        val handle = start()
        unlocked = true
        notifyUnlock()
        handle.cancel()
        notifyUnlock()
        assertEquals(1, readyCount)
        assertEquals(1, unsubscribeCount)
    }

    @Test
    fun alreadyUnlockedRunsImmediatelyWithoutSubscribing() {
        unlocked = true
        val handle = start()
        assertEquals(1, readyCount)
        assertFalse(::notifyUnlock.isInitialized)
        handle.cancel()
        assertEquals(1, readyCount)
        assertEquals(0, unsubscribeCount)
    }

    @Test
    fun synchronousUnlockDuringRegistrationDisposesReturnedSubscriptionOnce() {
        val handle = UnlockGate.run(
            isUnlocked = { unlocked },
            subscribe = { check ->
                unlocked = true
                check()
                CancelHandle { unsubscribeCount++ }
            },
            onUnlocked = { readyCount++ },
        )
        handle.cancel()
        assertEquals(1, readyCount)
        assertEquals(1, unsubscribeCount)
    }
}

package com.leovp.mvvm

import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScreenCountdownManagerTest {
    @Test
    fun `view model forwards warning settings to its countdown`() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val viewModel = object : BaseViewModel<BaseState, BaseAction<BaseState>>(
                initialState = object : BaseState {},
                countdownParam = ScreenCountdownManager.CountdownParam(
                    countdownDurationMillis = 2_000,
                    warningThresholdMillis = 1_000,
                    enableAutoReset = false,
                    enableWarning = true
                )
            ) {
                override fun getTagName() = "test"
            }
            val effects = mutableListOf<ScreenCountdownManager.CountdownEffect>()
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.requiredScreenCountdownComponent.countdownEffect.toList(effects)
            }
            viewModel.onResume()
            testScheduler.advanceTimeBy(1_001)
            viewModel.onPause()
            assertEquals(ScreenCountdownManager.CountdownEffect.ShowWarning(1), effects.single())
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `stop from the first state notification cancels the running job`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val scope = CoroutineScope(backgroundScope.coroutineContext + dispatcher)
        val manager = ScreenCountdownManager(
            scope, "test", 2_500L, 0L,
            nowNanos = { testScheduler.currentTime * 1_000_000L }
        )
        val effects = mutableListOf<ScreenCountdownManager.CountdownEffect>()
        scope.launch { manager.countdownEffect.toList(effects) }
        scope.launch {
            manager.countdownState.first { it.isCountingDown }
            manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Stop)
        }
        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        testScheduler.advanceTimeBy(1_001)
        assertEquals(ScreenCountdownManager.CountdownState(), manager.countdownState.value)
        testScheduler.advanceTimeBy(2_000)
        assertEquals(0, effects.size)
    }

    @Test
    fun `a partial last second expires at the configured deadline`() = runTest {
        val manager = ScreenCountdownManager(
            backgroundScope, "test", 2_500L, 0L,
            nowNanos = { testScheduler.currentTime * 1_000_000L }
        )
        val effects = mutableListOf<ScreenCountdownManager.CountdownEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.countdownEffect.toList(effects)
        }
        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        testScheduler.advanceTimeBy(2_500)
        assertEquals(500L, manager.countdownState.value.remainingTimeMillis)
        assertEquals(0, effects.size)
        testScheduler.runCurrent()
        assertEquals(ScreenCountdownManager.CountdownEffect.Timeout, effects.single())
        assertEquals(ScreenCountdownManager.CountdownState(), manager.countdownState.value)
    }

    @Test
    fun `stop immediately clears state and a new start uses the full duration`() = runTest {
        val manager = ScreenCountdownManager(
            backgroundScope, "test", 2_500L, 0L,
            nowNanos = { testScheduler.currentTime * 1_000_000L }
        )
        val effects = mutableListOf<ScreenCountdownManager.CountdownEffect>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.countdownEffect.toList(effects)
        }
        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        testScheduler.advanceTimeBy(1_100)
        assertEquals(1_500L, manager.countdownState.value.remainingTimeMillis)
        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Stop)
        assertEquals(ScreenCountdownManager.CountdownState(), manager.countdownState.value)
        testScheduler.advanceTimeBy(3_000)
        assertEquals(0, effects.size)
        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        testScheduler.runCurrent()
        assertEquals(2_500L, manager.countdownState.value.remainingTimeMillis)
    }

    @Test
    fun `sixty second countdown publishes every tick and emits each effect once`() = runTest {
        val manager = ScreenCountdownManager(
            scope = backgroundScope,
            tag = "test",
            countdownDurationMillis = 60_000L,
            warningThresholdMillis = 10_000L,
            enableWarning = true,
            nowNanos = { testScheduler.currentTime * 1_000_000L }
        )
        val values = mutableListOf<Long>()
        val effects = mutableListOf<ScreenCountdownManager.CountdownEffect>()
        val stateCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.countdownState
                .map { it.remainingTimeMillis }
                .filterNotNull()
                .take(61)
                .toList(values)
        }
        val effectCollector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.countdownEffect.take(2).toList(effects)
        }

        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        advanceUntilIdle()
        stateCollector.join()
        effectCollector.join()

        assertEquals((60 downTo 0).map { it * 1_000L }, values)
        assertEquals(
            listOf(
                ScreenCountdownManager.CountdownEffect.ShowWarning(10),
                ScreenCountdownManager.CountdownEffect.Timeout
            ),
            effects
        )
    }

    @Test
    fun `countdown publishes one value per logical tick even after an early wakeup`() = runTest {
        var nowMillis = 0L
        val manager = ScreenCountdownManager(
            scope = backgroundScope,
            tag = "test",
            countdownDurationMillis = 3_000L,
            warningThresholdMillis = 1_000L,
            nowNanos = { nowMillis * 1_000_000L }
        )
        val values = mutableListOf<Long>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            manager.countdownState
                .map { it.remainingTimeMillis }
                .filterNotNull()
                .take(4)
                .collect(values::add)
        }

        manager.handleCountdownEvent(ScreenCountdownManager.CountdownEvent.Start)
        nowMillis = 999L
        testScheduler.advanceTimeBy(1_000L)
        nowMillis = 2_000L
        testScheduler.advanceTimeBy(1_001L)
        nowMillis = 3_000L
        advanceUntilIdle()
        collector.join()

        assertEquals(listOf(3_000L, 2_000L, 1_000L, 0L), values)
    }
}

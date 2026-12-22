package id.nearyou.app.screens.settings

import id.nearyou.app.auth.InMemoryTokenStore
import id.nearyou.app.readreceipts.ReadReceiptsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** chat-read-receipts: the [SettingsViewModel] read-receipts switch (the screen behaviour is in SettingsScreenTest). */
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsReadReceiptsViewModelTest {
    @BeforeTest
    fun setMainDispatcher() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun resetMainDispatcher() {
        Dispatchers.resetMain()
    }

    // Each load answers from [seeds] in turn (the last repeats); null is a failed read.
    private class ScriptedRepository(vararg seeds: Boolean?) : ReadReceiptsRepository {
        private val queue = ArrayDeque(seeds.toList())
        var loads = 0
        val sets = mutableListOf<Boolean>()

        override suspend fun load(): Boolean? {
            loads++
            return if (queue.size > 1) queue.removeFirst() else queue.first()
        }

        override suspend fun set(value: Boolean): Boolean {
            sets += value
            return true
        }
    }

    private fun viewModel(repository: ReadReceiptsRepository?) =
        SettingsViewModel(tokenStore = InMemoryTokenStore(), readReceipts = repository)

    @Test
    fun reopeningSettingsAfterAFailedSeedReadsAgain() =
        runTest {
            val repository = ScriptedRepository(null, true)
            val first = viewModel(repository)
            assertFalse(first.readReceiptsSeeded.value, "a failed seed leaves the row disabled")
            first.onReadReceiptsToggle(false)
            assertEquals(emptyList(), repository.sets, "a tap on the disabled row sends nothing")

            val reopened = viewModel(repository) // a new SettingsRoute entry: a new ViewModel
            assertEquals(2, repository.loads, "the reopened screen reads again")
            assertTrue(reopened.readReceiptsSeeded.value)
            assertTrue(reopened.readReceiptsChecked.value)
        }

    @Test
    fun turningTheSwitchOnFromOff() =
        runTest {
            val repository = ScriptedRepository(false)
            val vm = viewModel(repository)
            assertFalse(vm.readReceiptsChecked.value)
            vm.onReadReceiptsToggle(true)
            assertEquals(listOf(true), repository.sets)
            assertTrue(vm.readReceiptsChecked.value)
        }

    @Test
    fun aSecondTapDuringTheWriteIsIgnored() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val sets = mutableListOf<Boolean>()
            val repository =
                object : ReadReceiptsRepository {
                    override suspend fun load(): Boolean = true

                    override suspend fun set(value: Boolean): Boolean {
                        sets += value
                        gate.await()
                        return true
                    }
                }
            val vm = viewModel(repository)
            vm.onReadReceiptsToggle(false)
            vm.onReadReceiptsToggle(true)
            vm.onReadReceiptsToggle(false)
            assertEquals(listOf(false), sets, "one write while the first is in flight")
            gate.complete(Unit)
            assertFalse(vm.readReceiptsChecked.value)
        }

    @Test
    fun noRepositoryLeavesTheRowDisabled() =
        runTest {
            val vm = viewModel(null)
            vm.onReadReceiptsToggle(true)
            assertFalse(vm.readReceiptsSeeded.value)
            assertFalse(vm.readReceiptsChecked.value)
        }
}

package com.ltt.gkd.ui.launch

import com.ltt.gkd.data.launch.AppLaunchRecord
import com.ltt.gkd.data.launch.AppLaunchStore
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * AppLaunchViewModel 行为单测（R-M10）。
 */
class AppLaunchViewModelTest {

    @Test
    fun `记录流直接暴露存储记录`() {
        val store = mockk<AppLaunchStore>(relaxed = true)
        val flow = MutableStateFlow<List<AppLaunchRecord>>(emptyList())
        every { store.records } returns flow
        val vm = AppLaunchViewModel(store)
        assertEquals(flow, vm.records)
    }

    @Test
    fun `清空记录委托给存储`() {
        val store = mockk<AppLaunchStore>(relaxed = true)
        every { store.clear() } just Runs
        AppLaunchViewModel(store).clearRecords()
        verify(exactly = 1) { store.clear() }
    }
}

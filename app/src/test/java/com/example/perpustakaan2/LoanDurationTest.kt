package com.example.perpustakaan2

import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.demoLabel
import com.example.perpustakaan2.data.model.durationText
import com.example.perpustakaan2.data.model.extensionText
import com.example.perpustakaan2.data.repository.LoanDurations
import com.example.perpustakaan2.data.repository.observeDurations
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class LoanDurationTest {
    @Test fun demoDurationsUseSecondsAndMinutes() {
        assertEquals("30 detik", durationText(30))
        assertEquals("1 menit", durationText(60))
        assertEquals("1 menit 30 detik", durationText(90))
        assertEquals("1 jam", durationText(3600))
    }

    @Test fun labelsReflectTheLoanAsIssued() {
        assertEquals("3 hari", Loan().extensionText)
        assertEquals("1 menit", Loan(demoSeconds = 60).extensionText)
        assertEquals("Demo Kilat · 30 detik", Loan(tipe = "kilat", demoSeconds = 30).demoLabel)
    }

    @Test fun openDetailFollowsDemoChangesAndIgnoresOtherProfileUpdates() = runBlocking {
        val settings = listOf(LoanDurations.normal, LoanDurations.demo(60, 30),
            LoanDurations.demo(90, 15), LoanDurations.normal)
        val displayed = mutableListOf<LoanDurations>()
        var calls = 0
        observeDurations(flowOf(null, null, "on", "on", "edit", "off"), { settings[calls++] }) {
            if (it != LoanDurations()) displayed.add(it)
        }
        assertEquals(settings, displayed)
        assertEquals(4, calls)
        assertEquals(" (1 menit)", displayed[1].regularLabel)
        assertEquals(" (30 detik)", displayed[1].quickLabel)
        assertEquals(" (7 hari)", displayed.last().regularLabel)
    }

    @Test fun newerSettingsCancelAnUnfinishedRequest() = runBlocking {
        var calls = 0
        val displayed = mutableListOf<LoanDurations>()
        observeDurations(flowOf(null, "changed"), {
            if (++calls == 1) awaitCancellation()
            LoanDurations.demo(60, 30)
        }) { displayed.add(it) }
        assertEquals(2, calls)
        assertEquals(LoanDurations.demo(60, 30), displayed.last())
    }
}

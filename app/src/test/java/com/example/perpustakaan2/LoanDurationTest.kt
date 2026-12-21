package com.example.perpustakaan2

import com.example.perpustakaan2.data.model.Loan
import com.example.perpustakaan2.data.model.demoLabel
import com.example.perpustakaan2.data.model.durationText
import com.example.perpustakaan2.data.model.extensionText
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
}

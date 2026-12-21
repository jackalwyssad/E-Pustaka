package com.example.perpustakaan2

import com.example.perpustakaan2.util.LibraryAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryAlertTest {
    private val now = 10_000_000L
    private val data = mapOf("event" to "due", "uid" to "reader", "id" to "loan1",
        "book" to "Bumi", "type" to "kilat", "dueAt" to (now + 30_000).toString(),
        "createdAt" to now.toString())

    @Test fun ignoreWrongAccountOrStaleMessages() {
        assertNull(LibraryAlert.parse(data, "other", now))
        assertNull(LibraryAlert.parse(data, "reader", now + 30_000))
        assertNull(LibraryAlert.parse(data - "id", "reader", now))
        assertNull(LibraryAlert.parse(data + ("event" to "returned"), "reader", now + 3_600_001))
    }

    @Test fun testMessageDoesNotClaimABookWasBorrowed() {
        val alert = LibraryAlert.parse(data + ("event" to "test"), "reader", now)!!
        assertEquals("Uji notifikasi E-Pustaka", alert.content(now)?.first)
    }

    @Test fun localAndPushUseSameKeyUntilDueDateChanges() {
        val alert = LibraryAlert.parse(data, "reader", now)!!
        val local = LibraryAlert("reader", "due", "loan1", "Bumi", true, now + 30_000)
        assertEquals(local.key, alert.key)
        assertNotEquals(local.key, alert.copy(dueAt = now + 60_000).key)
        assertNotEquals(local.key, alert.copy(event = "expired").key)
        assertEquals(true, alert.content(now)?.second?.contains("30 detik"))
        assertNull(alert.content(now + 30_000))
    }
}

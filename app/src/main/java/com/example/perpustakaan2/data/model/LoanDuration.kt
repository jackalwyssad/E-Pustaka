package com.example.perpustakaan2.data.model

internal fun durationText(seconds: Int): String = when {
    seconds <= 0 -> ""
    seconds % 3600 == 0 -> "${seconds / 3600} jam"
    seconds % 60 == 0 -> "${seconds / 60} menit"
    seconds < 60 -> "$seconds detik"
    else -> "${seconds / 60} menit ${seconds % 60} detik"
}

internal val Loan.extensionText: String
    get() = if (demoSeconds > 0) durationText(demoSeconds) else "3 hari"

internal val Loan.demoLabel: String
    get() {
        val kind = if (tipe == "kilat") "Kilat" else "Reguler"
        return "Demo $kind · ${durationText(demoSeconds)}"
    }

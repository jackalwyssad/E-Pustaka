package com.example.perpustakaan2.util

internal data class LibraryAlert(
    val uid: String, val event: String, val id: String, val book: String,
    val kilat: Boolean, val dueAt: Long
) {
    val key: String get() = "event_${uid}_${event}_${id}_" + if (event == "due") dueAt else 0

    fun content(now: Long): Pair<String, String>? {
        val name = if (kilat) "Sesi kilat" else "Peminjaman"
        val quoted = "“$book”"
        return when (event) {
            "test" -> "Uji notifikasi E-Pustaka" to "Pesan uji diterima. Tidak ada perubahan pada pinjaman."
            "borrowed" -> "$name berhasil" to "$quoted sudah ada di Rak Buku."
            "extended" -> "Peminjaman diperpanjang" to "Masa pinjam $quoted sudah diperpanjang."
            "auto" -> "Antrean otomatis dipinjam" to "$quoted sudah masuk ke Rak Buku."
            "available" -> "Buku antrean tersedia" to "$quoted sudah bisa kamu klaim."
            "queued" -> "Masuk antrean" to "Kamu masuk antrean untuk $quoted."
            "returned" -> "Buku dikembalikan" to "$quoted sudah dikembalikan."
            "expired" -> "$name berakhir" to "$quoted otomatis dikembalikan karena waktunya habis."
            "due" -> {
                val left = dueAt - now
                if (left <= 0) return null
                val remaining = when {
                    left < 60_000 -> "${(left + 999) / 1000} detik"
                    left < 3_600_000 -> "${(left + 59_999) / 60_000} menit"
                    else -> "${(left + 3_599_999) / 3_600_000} jam"
                }
                "$name hampir berakhir" to "Sisa waktu untuk $quoted sekitar $remaining."
            }
            else -> null
        }
    }

    companion object {
        fun parse(data: Map<String, String>, uid: String, now: Long): LibraryAlert? {
            if (uid.isBlank() || data["uid"] != uid) return null
            val id = data["id"]?.takeIf { it.isNotBlank() } ?: return null
            val event = data["event"] ?: return null
            val book = data["book"]?.takeIf { it.isNotBlank() } ?: return null
            val due = data["dueAt"]?.toLongOrNull() ?: return null
            val created = data["createdAt"]?.toLongOrNull() ?: return null
            if (created < now - 3_600_000L) return null
            if (event in setOf("borrowed", "auto", "extended", "due") && due <= now) return null
            return LibraryAlert(uid, event, id, book, data["type"] == "kilat", due)
        }
    }
}

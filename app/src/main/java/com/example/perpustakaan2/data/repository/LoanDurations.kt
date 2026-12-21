package com.example.perpustakaan2.data.repository

import com.example.perpustakaan2.data.model.durationText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

internal data class LoanDurations(val regularLabel: String = "", val quickLabel: String = "") {
    companion object {
        val normal = LoanDurations(" (7 hari)", " (2 jam)")
        fun demo(regular: Int, quick: Int) =
            LoanDurations(" (${durationText(regular)})", " (${durationText(quick)})")
    }
}

// Snapshot pertama juga memuat durasi akun yang belum pernah menerima revisi.
// Batalkan respons lama bila admin mengubah pengaturan saat permintaan masih berjalan.
internal suspend fun observeDurations(
    revisions: Flow<String?>,
    load: suspend () -> LoanDurations,
    render: (LoanDurations) -> Unit
) {
    revisions.distinctUntilChanged().collectLatest {
        render(LoanDurations())
        var retryDelay = 1_000L
        while (true) {
            val result = try {
                load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                delay(retryDelay)
                retryDelay = (retryDelay * 2).coerceAtMost(30_000L)
                continue
            }
            render(result)
            break
        }
    }
}

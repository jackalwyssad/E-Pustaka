package com.example.perpustakaan2.util

import android.view.View
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Perbarui hanya teks baris yang tampil, tanpa membaca ulang Firestore atau memuat ulang sampul.
internal class LoanCountdown(private val view: TextView) : Runnable, View.OnAttachStateChangeListener {
    private var dueAt = 0L
    private val dateFormat = SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.forLanguageTag("id-ID"))

    init { view.addOnAttachStateChangeListener(this) }

    fun bind(deadline: Long) {
        dueAt = deadline
        run()
    }

    override fun onViewAttachedToWindow(v: View) = run()
    override fun onViewDetachedFromWindow(v: View) { view.removeCallbacks(this) }

    override fun run() {
        view.removeCallbacks(this)
        val left = dueAt - System.currentTimeMillis()
        if (left <= 0) {
            view.text = "Waktu habis, menunggu pengembalian"
            return
        }
        val seconds = (left + 999) / 1_000
        val clock = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        view.text = if (left < Constants.MILLIS_PER_DAY) "Sisa waktu $clock"
            else "Jatuh tempo " + dateFormat.format(Date(dueAt))
        val delay = if (left < Constants.MILLIS_PER_DAY) (left - 1) % 1_000 + 1
            else left - Constants.MILLIS_PER_DAY + 1
        if (view.isAttachedToWindow) view.postDelayed(this, delay.coerceAtMost(60_000))
    }
}

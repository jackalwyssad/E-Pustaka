package com.example.perpustakaan2.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.perpustakaan2.R
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

// Kumpulan helper format UI (konversi dp, rupiah, waktu WIB) dan kerangka halaman programatik FeaturePage.
// Tidak memakai layout XML karena menyusun MaterialToolbar, ScrollView, kartu, dan tombol langsung di kode.
// Helper rupiah() dan timeWib() dipakai oleh AdminDashboardActivity, AdminReportsActivity, MainActivity, dan PlusActivity.
internal fun Context.dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

internal val indonesia = Locale.forLanguageTag("id-ID")
internal val jakarta: TimeZone = TimeZone.getTimeZone("Asia/Jakarta")

internal fun rupiah(value: Long): String = NumberFormat.getCurrencyInstance(indonesia).apply {
    maximumFractionDigits = 0
}.format(value)

internal fun timeWib(value: Long): String =
    SimpleDateFormat("d MMM yyyy, HH:mm 'WIB'", indonesia).apply { timeZone = jakarta }.format(Date(value))

// Kerangka halaman vertikal sederhana dengan toolbar kembali, ScrollView, dan helper tambah komponen.
internal class FeaturePage(private val activity: AppCompatActivity, title: String) {
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(activity.getColor(R.color.background))
    }
    val content = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(activity.dp(20), activity.dp(12), activity.dp(20), activity.dp(20))
    }

    init {
        val toolbar = MaterialToolbar(activity).apply {
            this.title = title
            setTitleTextColor(activity.getColor(R.color.text_primary))
            setNavigationIcon(R.drawable.ic_arrow_back)
            setNavigationContentDescription("Kembali")
            setNavigationOnClickListener { activity.finish() }
        }
        root.addView(toolbar, LinearLayout.LayoutParams(-1, activity.dp(56)))
        val scroll = ScrollView(activity).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        activity.setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }
    }

    // Tambah TextView biasa atau heading ke container pilihan.
    fun text(value: String, heading: Boolean = false, parent: LinearLayout = content): TextView =
        TextView(activity).apply {
            text = value
            textSize = if (heading) 19f else 15f
            setTextColor(activity.getColor(if (heading) R.color.primary else R.color.text_primary))
            if (heading) {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                ViewCompat.setAccessibilityHeading(this, true)
            }
            parent.addView(this, rowParams())
        }

    // Tambah tombol Material bergaya utama atau sekunder dengan aksi klik.
    fun button(value: String, primary: Boolean = false, action: () -> Unit): MaterialButton =
        MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonStyle).apply {
            text = value
            isAllCaps = false
            minimumHeight = activity.dp(48)
            cornerRadius = activity.dp(14)
            if (!primary) {
                setBackgroundTintList(android.content.res.ColorStateList.valueOf(activity.getColor(R.color.primary_light)))
                setTextColor(activity.getColor(R.color.primary))
            }
            setOnClickListener { action() }
            content.addView(this, rowParams())
        }

    // Buat kartu berisi beberapa baris teks (pasangan teks dan penanda heading).
    fun card(lines: List<Pair<String, Boolean>>) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(activity.dp(16), activity.dp(8), activity.dp(16), activity.dp(12))
        }
        val card = MaterialCardView(activity).apply {
            radius = activity.dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = activity.dp(1)
            strokeColor = activity.getColor(R.color.outline)
            setCardBackgroundColor(activity.getColor(R.color.surface))
            addView(box, ViewGroup.LayoutParams(-1, -2))
        }
        lines.forEach { (label, heading) -> text(label, heading, box) }
        content.addView(card, rowParams())
    }

    fun add(view: View) = content.addView(view, rowParams())

    private fun rowParams() = LinearLayout.LayoutParams(-1, -2).apply {
        topMargin = activity.dp(8)
    }
}

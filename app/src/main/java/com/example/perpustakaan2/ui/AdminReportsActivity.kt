package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import com.example.perpustakaan2.util.UserMessage
import android.app.DatePickerDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.data.repository.localLibraryReport
import com.example.perpustakaan2.databinding.ActivityAdminReportsBinding
import com.example.perpustakaan2.databinding.DialogExportExcelBinding
import com.example.perpustakaan2.databinding.DialogManualConfirmBinding
import com.example.perpustakaan2.databinding.DialogRejectProofBinding
import com.example.perpustakaan2.databinding.DialogVerifyProofBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.DateFormatSymbols
import java.text.SimpleDateFormat
import java.util.Calendar

// Halaman laporan admin untuk aktivitas perpustakaan serta transaksi langganan E-Pustaka Plus.
// Memakai layout activity_admin_reports.xml, dialog_export_excel.xml, dan dialog_verify_proof.xml.
// Terhubung ke EpustakaApi (/reports, confirm/reject bukti bayar), localLibraryReport, dan ekspor CSV/Excel.
// Dibuka dari AdminDashboardActivity.
class AdminReportsActivity : AppCompatActivity() {
    private val api = EpustakaApi()
    private lateinit var binding: ActivityAdminReportsBinding
    private val date = SimpleDateFormat("yyyy-MM-dd", indonesia).apply { timeZone = jakarta }
    private val displayDate = SimpleDateFormat("d MMM yyyy", indonesia).apply { timeZone = jakarta }
    private var end = calendar()
    private var start = calendar().apply { set(Calendar.DAY_OF_MONTH, 1) }
    private var tab = 0
    private var query = ""
    private var index = 0
    private var currentReport: JSONObject? = null
    private var loadJob: Job? = null
    private var export: String? = null
    private var exportJob: Job? = null
    private var pendingWorkbook: File? = null
    private var suppressSearchEvent = false

    private val saveExcel = registerForActivityResult(ActivityResultContracts.CreateDocument(XLSX_MIME)) { uri ->
        val file = pendingWorkbook ?: return@registerForActivityResult
        pendingWorkbook = null
        updateExcelButtonState()
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (uri != null) file.inputStream().use { input ->
                        checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { input.copyTo(it) }
                    }
                }
                if (uri != null) toast("Laporan Excel disimpan.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                toast("Gagal menyimpan laporan Excel.")
            } finally {
                file.delete()
            }
        }
    }

    private val saveCsv = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val csv = export
        export = null
        if (uri != null && csv != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write("\uFEFF" + csv) }
                }
                toast("Laporan CSV disimpan.")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(this@AdminReportsActivity, "Gagal menyimpan laporan.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAdminReportsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        pendingWorkbook = savedInstanceState?.getString("pendingWorkbook")
            ?.let { File(cacheDir, it) }?.takeIf(File::isFile)

        setupHeaderAndControls()
        updatePeriodText()
        load()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        pendingWorkbook?.let { outState.putString("pendingWorkbook", it.name) }
        super.onSaveInstanceState(outState)
    }

    // Atur tab laporan, pencarian, filter periode, tombol ekspor CSV/Excel, dan navigasi halaman.
    private fun setupHeaderAndControls() {
        binding.btnBackReports.setOnClickListener { finish() }
        binding.btnRefreshReports.setOnClickListener { load() }
        binding.swipeReports.setColorSchemeColors(getColor(R.color.primary))
        binding.swipeReports.setOnRefreshListener { load() }

        ReportType.entries.forEach { type ->
            binding.tabReports.addTab(binding.tabReports.newTab().setText(type.label))
        }
        binding.tabReports.getTabAt(tab)?.select()
        binding.tabReports.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(selected: TabLayout.Tab) {
                if (tab == selected.position) return
                tab = selected.position
                index = 0
                query = ""
                suppressSearchEvent = true
                binding.etReportSearch.setText("")
                suppressSearchEvent = false
                load()
            }
            override fun onTabUnselected(selected: TabLayout.Tab) = Unit
            override fun onTabReselected(selected: TabLayout.Tab) = Unit
        })

        binding.btnChangePeriod.setOnClickListener { periodDialog() }
        binding.btnExportExcel.setOnClickListener { showExcelDialog() }
        binding.btnExportCsv.setOnClickListener { exportCurrentCsv() }
        binding.btnRetryReport.setOnClickListener { load() }

        binding.etReportSearch.doAfterTextChanged {
            if (suppressSearchEvent) return@doAfterTextChanged
            query = it?.toString().orEmpty()
            index = 0
            currentReport?.let { report -> renderRows(report) }
        }

        binding.btnPrevPage.setOnClickListener {
            if (index > 0) {
                index -= 1
                currentReport?.let { report -> renderRows(report) }
                binding.scrollReports.smoothScrollTo(0, binding.tvDetailsHeading.top)
            }
        }
        binding.btnNextPage.setOnClickListener {
            index += 1
            currentReport?.let { report -> renderRows(report) }
            binding.scrollReports.smoothScrollTo(0, binding.tvDetailsHeading.top)
        }
    }

    private fun updatePeriodText() {
        binding.tvReportPeriod.text = "${displayDate.format(start.time)} - ${displayDate.format(end.time)}"
    }

    private fun updateExcelButtonState() {
        val busy = exportJob?.isActive == true
        binding.btnExportExcel.text = if (busy) "Menyiapkan..." else "Ekspor Excel"
        binding.btnExportExcel.isEnabled = !busy && pendingWorkbook == null
    }

    // Muat ulang data laporan sesuai tab aktif dan rentang tanggal terpilih.
    private fun load() {
        loadJob?.cancel()
        currentReport = null
        updatePeriodText()
        updateExcelButtonState()
        binding.btnExportCsv.isEnabled = false
        binding.cardSandboxNotice.visibility = View.GONE
        binding.layoutReportContent.visibility = View.GONE
        binding.layoutReportError.visibility = View.GONE
        binding.layoutReportLoading.visibility = View.VISIBLE

        loadJob = lifecycleScope.launch {
            val type = ReportType.entries[tab]
            try {
                val report = fetchReport(type, start, end)
                currentReport = report
                renderReport(report)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                binding.layoutReportLoading.visibility = View.GONE
                binding.layoutReportContent.visibility = View.GONE
                binding.layoutReportError.visibility = View.VISIBLE
                binding.tvReportError.text = Constants.translateError(error, "Laporan belum bisa dimuat. Coba lagi.")
            } finally {
                binding.swipeReports.isRefreshing = false
            }
        }
    }

    // Ambil laporan dari EpustakaApi, atau hitung lokal untuk tab perpustakaan saat bukan build protected.
    private suspend fun fetchReport(type: ReportType, from: Calendar, to: Calendar): JSONObject {
        val first = date.format(from.time)
        val last = date.format(to.time)
        if (first > last) throw UserMessage("Tanggal akhir harus pada atau setelah tanggal mulai.")
        return if (type == ReportType.LIBRARY && !EpustakaApi.protectedBuild) {
            localLibraryReport(date.parse(first)!!.time, date.parse(last)!!.time + 86_400_000L)
        } else api.get("/reports?tab=${type.key}&start=$first&end=$last")
    }

    // Tampilkan kartu metrik dan daftar baris laporan setelah data diterima.
    private fun renderReport(report: JSONObject) {
        binding.layoutReportLoading.visibility = View.GONE
        binding.layoutReportError.visibility = View.GONE
        binding.layoutReportContent.visibility = View.VISIBLE
        binding.btnExportCsv.isEnabled = true

        val isPlusTab = tab == ReportType.PLUS.ordinal
        binding.cardSandboxNotice.visibility = if (report.optString("mode") == "sandbox") View.VISIBLE else View.GONE
        binding.tilReportSearch.hint = if (isPlusTab) "Cari ID pesanan, akun, atau status" else "Cari judul buku atau aktivitas"
        binding.tvDetailsHeading.text = if (isPlusTab) "Riwayat pesanan langganan" else "Aktivitas koleksi buku"

        renderMetrics(report.getJSONArray("metrics"), isPlusTab)
        renderRows(report)
    }

    // Susun kartu hero omzet Plus dan grid metrik utama maupun metrik yang belum tersedia.
    private fun renderMetrics(metrics: JSONArray, isPlusTab: Boolean) {
        binding.layoutMetricsGrid.removeAllViews()
        binding.layoutSecondaryMetrics.removeAllViews()
        binding.cardSecondaryMetrics.visibility = View.GONE

        val allItems = (0 until metrics.length()).map { metrics.getJSONObject(it) }
        val heroConsumed = mutableSetOf<Int>()

        if (isPlusTab) {
            val revenueIdx = allItems.indexOfFirst {
                val lbl = it.optString("label")
                it.optString("format") == "idr" && (lbl.contains("Omzet", true) || lbl.contains("bruto", true))
            }
            val activeIdx = allItems.indexOfFirst { it.optString("label").contains("Plus aktif", true) }
            val confirmedIdx = allItems.indexOfFirst {
                val lbl = it.optString("label")
                it.optString("format") != "idr" && lbl.contains("Pembayaran terkonfirmasi", true)
            }

            if (revenueIdx >= 0) {
                val revItem = allItems[revenueIdx]
                binding.cardRevenueHero.visibility = View.VISIBLE
                binding.tvHeroRevenueLabel.text = revItem.getString("label")
                binding.tvHeroRevenueValue.text = if (revItem.isNull("value")) "Rp0" else rupiah(revItem.getLong("value"))
                binding.tvHeroActivePlus.text = activeIdx.takeIf { it >= 0 }?.let { formatMetricValue(allItems[it]) } ?: "0"
                binding.tvHeroConfirmedCount.text = confirmedIdx.takeIf { it >= 0 }?.let { formatMetricValue(allItems[it]) } ?: "0"
                heroConsumed.add(revenueIdx)
                if (activeIdx >= 0) heroConsumed.add(activeIdx)
                if (confirmedIdx >= 0) heroConsumed.add(confirmedIdx)
            } else {
                binding.cardRevenueHero.visibility = View.GONE
            }
        } else {
            binding.cardRevenueHero.visibility = View.GONE
        }

        val remaining = allItems.withIndex().filter { it.index !in heroConsumed }.map { it.value }
        val (unavailableItems, primaryItems) = remaining.partition { it.isNull("value") }

        primaryItems.chunked(2).forEachIndexed { rowIdx, pair ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            pair.forEachIndexed { colIdx, item ->
                val card = buildMetricCard(item)
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (colIdx == 0 && pair.size == 2) marginEnd = dp(6)
                    if (colIdx == 1) marginStart = dp(6)
                }
                row.addView(card, lp)
            }
            if (pair.size == 1) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(6) })
            }
            val rowParams = LinearLayout.LayoutParams(-1, -2).apply {
                if (rowIdx > 0) topMargin = dp(10)
            }
            binding.layoutMetricsGrid.addView(row, rowParams)
        }

        if (unavailableItems.isNotEmpty()) {
            binding.cardSecondaryMetrics.visibility = View.VISIBLE
            binding.layoutSecondaryMetrics.addView(TextView(this).apply {
                text = "Rincian penyelesaian penyedia"
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, 0, 0, dp(6))
            })
            unavailableItems.forEachIndexed { idx, item ->
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, dp(4))
                }
                line.addView(TextView(this).apply {
                    text = item.getString("label")
                    textSize = 12f
                    setTextColor(getColor(R.color.text_secondary))
                }, LinearLayout.LayoutParams(0, -2, 1f))
                line.addView(TextView(this).apply {
                    text = "Belum tersedia"
                    textSize = 12f
                    setTextColor(getColor(R.color.text_tertiary))
                })
                binding.layoutSecondaryMetrics.addView(line)
                if (idx < unavailableItems.lastIndex) {
                    binding.layoutSecondaryMetrics.addView(View(this).apply {
                        setBackgroundColor(getColor(R.color.outline_variant))
                    }, LinearLayout.LayoutParams(-1, dp(1)))
                }
            }
        }
    }

    private fun buildMetricCard(item: JSONObject): MaterialCardView {
        val label = item.getString("label")
        val valueText = formatMetricValue(item)
        val numericVal = if (item.isNull("value")) 0L else item.optLong("value", 0L)
        val isAlert = numericVal > 0 && (label.contains("Terlambat", true) || label.contains("gagal", true) || label.contains("Kedaluwarsa", true))

        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        inner.addView(TextView(this).apply {
            text = valueText
            textSize = if (item.optString("format") == "idr") 16f else 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(if (isAlert) R.color.error else R.color.primary))
            maxLines = 1
        })
        inner.addView(TextView(this).apply {
            text = label
            textSize = 12f
            setTextColor(getColor(R.color.text_secondary))
            setPadding(0, dp(4), 0, 0)
            maxLines = 2
        })

        return MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = getColor(if (isAlert) R.color.error else R.color.outline)
            setCardBackgroundColor(getColor(if (isAlert) R.color.error_container else R.color.surface))
            addView(inner, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun formatMetricValue(item: JSONObject): String = when {
        item.isNull("value") -> "Belum tersedia"
        item.optString("format") == "idr" -> rupiah(item.getLong("value"))
        else -> item.getLong("value").toString()
    }

    // Render daftar hasil filter pencarian dengan paginasi 15 item per halaman.
    private fun renderRows(report: JSONObject) {
        val list = binding.layoutReportRows
        list.removeAllViews()
        val columns = report.getJSONArray("columns").strings()
        val rows = filteredRows(report)
        binding.tvResultsCount.text = "${rows.size} hasil"

        val size = 15
        val pages = (rows.size + size - 1) / size
        if (pages == 0) {
            binding.layoutPagination.visibility = View.GONE
            val emptyCard = MaterialCardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = getColor(R.color.outline)
                setCardBackgroundColor(getColor(R.color.surface))
                addView(TextView(this@AdminReportsActivity).apply {
                    text = if (query.isBlank()) "Belum ada data tercatat pada periode ini." else "Tidak ada hasil untuk pencarian \"$query\"."
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setTextColor(getColor(R.color.text_secondary))
                    setPadding(dp(20), dp(28), dp(20), dp(28))
                })
            }
            list.addView(emptyCard, LinearLayout.LayoutParams(-1, -2))
            return
        }

        index = index.coerceIn(0, pages - 1)
        val isPlusTab = tab == ReportType.PLUS.ordinal
        val orderMetaMap = report.optJSONObject("orderMeta")
        rows.drop(index * size).take(size).forEachIndexed { rowPosition, row ->
            val card = if (isPlusTab) {
                val orderId = row.getOrNull(0).orEmpty()
                buildPlusRowCard(columns, row, orderMetaMap?.optJSONObject(orderId))
            } else {
                buildLibraryRowCard(columns, row)
            }
            val lp = LinearLayout.LayoutParams(-1, -2).apply {
                if (rowPosition > 0) topMargin = dp(10)
            }
            list.addView(card, lp)
        }

        if (pages > 1) {
            binding.layoutPagination.visibility = View.VISIBLE
            binding.tvPageInfo.text = "Hal ${index + 1} / $pages"
            binding.btnPrevPage.isEnabled = index > 0
            binding.btnNextPage.isEnabled = index + 1 < pages
        } else {
            binding.layoutPagination.visibility = View.GONE
        }
    }

    // Bangun kartu baris aktivitas buku untuk tab Perpustakaan.
    private fun buildLibraryRowCard(columns: List<String>, row: List<String>): MaterialCardView {
        val title = row.getOrNull(0).orEmpty().ifBlank { "-" }
        val activityLabel = row.getOrNull(1).orEmpty().ifBlank { "Aktivitas" }
        val count = row.getOrNull(2).orEmpty().ifBlank { "0" }
        val isPlusRead = activityLabel.contains("Plus", true)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        val left = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        left.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(R.color.text_primary))
        })
        left.addView(TextView(this).apply {
            text = activityLabel
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(if (isPlusRead) R.color.primary_dark else R.color.primary))
            setBackgroundResource(if (isPlusRead) R.drawable.bg_badge_gold else R.drawable.bg_badge_primary)
            setPadding(dp(10), dp(3), dp(10), dp(3))
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })

        val right = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        right.addView(TextView(this).apply {
            text = count
            textSize = 18f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(R.color.primary))
        })
        right.addView(TextView(this).apply {
            text = columns.getOrNull(2) ?: "Jumlah"
            textSize = 11f
            setTextColor(getColor(R.color.text_tertiary))
        })

        container.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
        container.addView(right, LinearLayout.LayoutParams(-2, -2))

        return MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(1)
            strokeColor = getColor(R.color.outline)
            setCardBackgroundColor(getColor(R.color.surface))
            addView(container, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // Bangun kartu pesanan langganan Plus beserta status, banner bukti bayar, dan tombol verifikasi admin.
    private fun buildPlusRowCard(columns: List<String>, row: List<String>, meta: JSONObject?): MaterialCardView {
        val orderId = row.getOrNull(0).orEmpty().ifBlank { "-" }
        val statusText = row.getOrNull(5).orEmpty().ifBlank { "Menunggu" }
        val baseAmount = row.getOrNull(3)?.toLongOrNull()
        val totalQris = row.getOrNull(4)?.toLongOrNull()

        val (badgeBg, badgeColor) = when {
            statusText.equals("Lunas", true) -> R.drawable.bg_badge_success to R.color.success
            statusText.contains("Gagal", true) || statusText.contains("Kedaluwarsa", true) -> R.drawable.bg_badge_error to R.color.error
            statusText.contains("Refund", true) -> R.drawable.bg_badge_neutral to R.color.text_secondary
            else -> R.drawable.bg_badge_gold to R.color.primary_dark
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }

        // Top row: Order ID + Status Pill
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = orderId
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(R.color.text_primary))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
        topRow.addView(TextView(this).apply {
            text = statusText
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(getColor(badgeColor))
            setBackgroundResource(badgeBg)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        })
        container.addView(topRow, LinearLayout.LayoutParams(-1, -2))

        // Amount row
        if (totalQris != null || baseAmount != null) {
            val amountRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            amountRow.addView(TextView(this).apply {
                text = rupiah(totalQris ?: baseAmount ?: 0L)
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.primary))
            })
            if (baseAmount != null && totalQris != null && baseAmount != totalQris) {
                amountRow.addView(TextView(this).apply {
                    text = "  (Dasar ${rupiah(baseAmount)})"
                    textSize = 12f
                    setTextColor(getColor(R.color.text_tertiary))
                })
            }
            container.addView(amountRow, LinearLayout.LayoutParams(-1, -2))
        }

        // Divider + Details
        container.addView(View(this).apply {
            setBackgroundColor(getColor(R.color.outline_variant))
        }, LinearLayout.LayoutParams(-1, dp(1)).apply {
            topMargin = dp(10)
            bottomMargin = dp(8)
        })

        val metaIndices = listOf(1, 2, 6, 7, 8)
        metaIndices.forEach { colIdx ->
            val label = columns.getOrNull(colIdx) ?: return@forEach
            val value = row.getOrNull(colIdx).orEmpty().trim()
            if (value.isBlank() || value == "–" || value == "-") return@forEach
            val metaLine = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(2), 0, dp(2))
            }
            metaLine.addView(TextView(this).apply {
                text = label
                textSize = 12f
                setTextColor(getColor(R.color.text_tertiary))
            }, LinearLayout.LayoutParams(dp(120), -2))
            metaLine.addView(TextView(this).apply {
                text = value
                textSize = 12f
                setTextColor(getColor(R.color.text_primary))
            }, LinearLayout.LayoutParams(0, -2, 1f))
            container.addView(metaLine, LinearLayout.LayoutParams(-1, -2))
        }

        val hasProof = meta?.optBoolean("hasProof") == true
        val proofUploadedAt = meta?.optLong("proofUploadedAt") ?: 0L
        val proofNote = meta?.optString("proofNote").orEmpty().trim()
        val proofRejectedReason = meta?.optString("proofRejectedReason").orEmpty().trim()
        val accountId = row.getOrNull(1).orEmpty().ifBlank { "-" }
        val displayAmount = totalQris ?: baseAmount ?: 0L

        val canConfirmManually = EpustakaApi.protectedBuild &&
            orderId.startsWith("ep-") &&
            !statusText.equals("Lunas", ignoreCase = true) &&
            !statusText.contains("Refund", ignoreCase = true) &&
            !statusText.contains("dikembalikan", ignoreCase = true)

        if (hasProof && canConfirmManually) {
            val isRejected = proofRejectedReason.isNotEmpty()
            val banner = TextView(this).apply {
                text = if (isRejected) {
                    "Bukti sebelumnya ditolak: $proofRejectedReason"
                } else {
                    buildString {
                        append("User mengunggah bukti pembayaran")
                        if (proofUploadedAt > 0L) append(" (${timeWib(proofUploadedAt)})")
                        append(" · Perlu diperiksa")
                        if (proofNote.isNotEmpty()) append("\nCatatan: \"$proofNote\"")
                    }
                }
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(if (isRejected) R.color.error else R.color.primary_dark))
                setBackgroundResource(if (isRejected) R.drawable.bg_badge_error else R.drawable.bg_badge_gold)
                setPadding(dp(12), dp(8), dp(12), dp(8))
            }
            container.addView(banner, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

            val reviewBtn = MaterialButton(this).apply {
                text = "Lihat Bukti & Konfirmasi"
                textSize = 13f
                isAllCaps = false
                cornerRadius = dp(12)
                setBackgroundColor(getColor(R.color.primary))
                setTextColor(getColor(R.color.white))
                setOnClickListener {
                    showVerifyProofDialog(
                        orderId = orderId,
                        accountId = accountId,
                        amount = displayAmount,
                        proofUploadedAt = proofUploadedAt,
                        proofNote = proofNote,
                        allowAction = true
                    )
                }
            }
            container.addView(reviewBtn, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(8) })
        } else if (hasProof && EpustakaApi.protectedBuild && orderId.startsWith("ep-")) {
            val viewBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Lihat Bukti Pembayaran"
                textSize = 12f
                isAllCaps = false
                cornerRadius = dp(12)
                setTextColor(getColor(R.color.primary))
                strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.outline))
                strokeWidth = dp(1)
                setOnClickListener {
                    showVerifyProofDialog(
                        orderId = orderId,
                        accountId = accountId,
                        amount = displayAmount,
                        proofUploadedAt = proofUploadedAt,
                        proofNote = proofNote,
                        allowAction = false
                    )
                }
            }
            container.addView(viewBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(10) })
        } else if (canConfirmManually) {
            val confirmBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Konfirmasi Lunas Manual (Tanpa Bukti)"
                textSize = 12f
                isAllCaps = false
                cornerRadius = dp(12)
                setTextColor(getColor(R.color.success))
                strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.success))
                strokeWidth = dp(1)
                setOnClickListener {
                    showManualConfirmDialog(orderId, accountId, displayAmount)
                }
            }
            container.addView(confirmBtn, LinearLayout.LayoutParams(-1, dp(42)).apply { topMargin = dp(12) })
        }

        return MaterialCardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(if (hasProof && canConfirmManually) 1 else 1)
            strokeColor = getColor(if (hasProof && canConfirmManually) R.color.gold_border else R.color.outline)
            setCardBackgroundColor(getColor(R.color.surface))
            addView(container, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // Dialog verifikasi bukti bayar: muat foto dari backend lalu admin bisa konfirmasi lunas atau tolak.
    private fun showVerifyProofDialog(
        orderId: String,
        accountId: String,
        amount: Long,
        proofUploadedAt: Long,
        proofNote: String,
        allowAction: Boolean
    ) {
        val dialogBinding = DialogVerifyProofBinding.inflate(layoutInflater)
        dialogBinding.tvVerifyAmount.text = if (amount > 0L) rupiah(amount) else "-"
        dialogBinding.tvVerifyMeta.text = buildString {
            append("Pesanan: $orderId\n")
            append("Akun: $accountId")
            if (proofUploadedAt > 0L) append("\nDiunggah: ${timeWib(proofUploadedAt)}")
        }
        if (proofNote.isNotEmpty()) {
            dialogBinding.tvVerifyUserNote.visibility = View.VISIBLE
            dialogBinding.tvVerifyUserNote.text = "Catatan pengguna: \"$proofNote\""
        } else {
            dialogBinding.tvVerifyUserNote.visibility = View.GONE
        }
        dialogBinding.layoutVerifyActions.visibility = if (allowAction) View.VISIBLE else View.GONE

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialogBinding.btnCloseVerifyProof.setOnClickListener { dialog.dismiss() }

        dialogBinding.btnApproveProof.setOnClickListener {
            dialogBinding.btnApproveProof.isEnabled = false
            dialogBinding.btnRejectProof.isEnabled = false
            dialogBinding.btnApproveProof.text = "Memproses..."
            lifecycleScope.launch {
                try {
                    api.post("/admin/plus/order/$orderId/confirm", JSONObject())
                    dialog.dismiss()
                    toast("Pembayaran dikonfirmasi lunas & E-Pustaka Plus aktif.")
                    load()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    dialogBinding.btnApproveProof.isEnabled = true
                    dialogBinding.btnRejectProof.isEnabled = true
                    dialogBinding.btnApproveProof.text = "Konfirmasi Lunas"
                    toast(Constants.translateError(error, "Gagal mengonfirmasi pembayaran."))
                }
            }
        }

        dialogBinding.btnRejectProof.setOnClickListener {
            showRejectProofReasonDialog(orderId) {
                dialog.dismiss()
                load()
            }
        }

        dialog.show()

        // Load authenticated payment proof photo from backend
        lifecycleScope.launch {
            try {
                val bitmap = api.paymentProofImage(orderId)
                if (!dialog.isShowing) return@launch
                dialogBinding.layoutVerifyLoading.visibility = View.GONE
                dialogBinding.ivVerifyProofPhoto.visibility = View.VISIBLE
                dialogBinding.ivVerifyProofPhoto.setImageBitmap(bitmap)
                dialogBinding.tvVerifyZoomHint.visibility = View.VISIBLE
                dialogBinding.ivVerifyProofPhoto.setOnClickListener {
                    showFullScreenProofImage(bitmap)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (!dialog.isShowing) return@launch
                dialogBinding.pbVerifyProof.visibility = View.GONE
                dialogBinding.tvVerifyProofStatus.text =
                    Constants.translateError(error, "Foto bukti pembayaran gagal dimuat.")
            }
        }
    }

    // Tampilkan foto bukti pembayaran ukuran penuh saat gambar diklik.
    private fun showFullScreenProofImage(bitmap: android.graphics.Bitmap) {
        val imageView = android.widget.ImageView(this).apply {
            setImageBitmap(bitmap)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        MaterialAlertDialogBuilder(this)
            .setView(imageView)
            .setPositiveButton("Tutup", null)
            .show()
    }

    // Minta alasan penolakan bukti bayar dari admin lalu kirim ke endpoint reject-proof.
    private fun showRejectProofReasonDialog(orderId: String, onRejected: () -> Unit) {
        val dialogBinding = DialogRejectProofBinding.inflate(layoutInflater)
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnCloseRejectProof.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancelRejectProof.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSubmitRejectProof.setOnClickListener {
            val reason = dialogBinding.etRejectProofReason.text?.toString()?.trim().orEmpty()
            dialogBinding.tvRejectProofError.visibility = View.GONE
            dialogBinding.btnSubmitRejectProof.isEnabled = false
            dialogBinding.btnCancelRejectProof.isEnabled = false
            dialogBinding.btnSubmitRejectProof.text = "Memproses..."
            lifecycleScope.launch {
                try {
                    api.post("/admin/plus/order/$orderId/reject-proof", JSONObject().put("reason", reason))
                    dialog.dismiss()
                    toast("Bukti ditolak. Pengguna dapat mengunggah ulang bukti yang sesuai.")
                    onRejected()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    dialogBinding.tvRejectProofError.text =
                        Constants.translateError(error, "Gagal menolak bukti pembayaran.")
                    dialogBinding.tvRejectProofError.visibility = View.VISIBLE
                    dialogBinding.btnSubmitRejectProof.isEnabled = true
                    dialogBinding.btnCancelRejectProof.isEnabled = true
                    dialogBinding.btnSubmitRejectProof.text = "Tolak Bukti"
                }
            }
        }
        dialog.show()
    }

    // Konfirmasi pelunasan manual tanpa foto bukti jika notifikasi pembayaran otomatis terlewat.
    private fun showManualConfirmDialog(orderId: String, accountId: String, amount: Long) {
        val dialogBinding = DialogManualConfirmBinding.inflate(layoutInflater)
        val amountLabel = if (amount > 0L) rupiah(amount) else "-"
        dialogBinding.tvManualConfirmAmount.text = amountLabel
        dialogBinding.tvManualConfirmOrderId.text = "Pesanan: $orderId"
        dialogBinding.tvManualConfirmAccountId.text = "Akun: $accountId"

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnCloseManualConfirm.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancelManualConfirm.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnSubmitManualConfirm.setOnClickListener {
            dialogBinding.tvManualConfirmError.visibility = View.GONE
            dialogBinding.btnSubmitManualConfirm.isEnabled = false
            dialogBinding.btnCancelManualConfirm.isEnabled = false
            dialogBinding.btnSubmitManualConfirm.text = "Memproses..."
            lifecycleScope.launch {
                try {
                    api.post("/admin/plus/order/$orderId/confirm", JSONObject())
                    dialog.dismiss()
                    toast("Pembayaran dikonfirmasi lunas & E-Pustaka Plus aktif.")
                    load()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    val message = Constants.translateError(error, "Gagal mengonfirmasi pembayaran.")
                    dialogBinding.tvManualConfirmError.text = message
                    dialogBinding.tvManualConfirmError.visibility = View.VISIBLE
                    dialogBinding.btnSubmitManualConfirm.isEnabled = true
                    dialogBinding.btnCancelManualConfirm.isEnabled = true
                    dialogBinding.btnSubmitManualConfirm.text = "Ya, Tandai Lunas"
                    toast(message)
                }
            }
        }
        dialog.show()
    }

    // Ubah baris laporan yang sedang tampil jadi format CSV lalu buka picker simpan dokumen.
    private fun exportCurrentCsv() {
        val report = currentReport ?: return
        val rows = listOf(report.getJSONArray("columns").strings()) + filteredRows(report)
        export = rows.joinToString("\r\n") { row ->
            row.joinToString(",") { item ->
                val safe = if (item.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$item" else item
                "\"${safe.replace("\"", "\"\"")}\""
            }
        }
        saveCsv.launch("epustaka-laporan-${date.format(start.time)}.csv")
    }

    // Tampilkan dialog pilih jenis laporan dan rentang bulan/tahun untuk ekspor Excel.
    private fun showExcelDialog() {
        val dialogBinding = DialogExportExcelBinding.inflate(layoutInflater)
        val types = ReportType.entries.filter { EpustakaApi.protectedBuild || it == ReportType.LIBRARY }
        val reportOptions = types.map { listOf(it) } + if (types.size > 1) listOf(types) else emptyList()
        val reportLabels = reportOptions.map { it.singleOrNull()?.label ?: "Kedua laporan" }
        val months = DateFormatSymbols(indonesia).months.take(12)

        fun spinnerAdapter(items: List<String>) = ArrayAdapter(this, R.layout.item_spinner_selected, items).apply {
            setDropDownViewResource(R.layout.item_spinner_dropdown)
        }

        dialogBinding.spExcelReportType.adapter = spinnerAdapter(reportLabels)
        dialogBinding.spExcelReportType.setSelection(types.indexOf(ReportType.entries[tab]).coerceAtLeast(0))

        dialogBinding.spFromMonth.adapter = spinnerAdapter(months)
        dialogBinding.spFromMonth.setSelection(start.get(Calendar.MONTH))
        dialogBinding.etFromYear.setText(start.get(Calendar.YEAR).toString())

        dialogBinding.spToMonth.adapter = spinnerAdapter(months)
        dialogBinding.spToMonth.setSelection(end.get(Calendar.MONTH))
        dialogBinding.etToYear.setText(end.get(Calendar.YEAR).toString())

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.show()

        dialogBinding.btnCancelExcel.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnConfirmExcel.setOnClickListener {
            val fromYear = dialogBinding.etFromYear.text?.toString()?.toIntOrNull()?.takeIf { it in 1000..9999 }
            val toYear = dialogBinding.etToYear.text?.toString()?.toIntOrNull()?.takeIf { it in 1000..9999 }
            val first = fromYear?.let { calendar().apply { clear(); set(it, dialogBinding.spFromMonth.selectedItemPosition, 1) } }
            val last = toYear?.let {
                calendar().apply {
                    clear()
                    set(it, dialogBinding.spToMonth.selectedItemPosition, 1)
                    set(Calendar.DAY_OF_MONTH, getActualMaximum(Calendar.DAY_OF_MONTH))
                }
            }
            if (first == null || last == null || first.after(last)) {
                dialogBinding.tvExcelError.text = "Masukkan tahun empat digit dan pastikan bulan akhir pada atau setelah bulan awal."
                dialogBinding.tvExcelError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            dialog.dismiss()
            exportExcel(reportOptions[dialogBinding.spExcelReportType.selectedItemPosition], first, last)
        }
    }

    // Ambil data laporan sesuai rentang pilihan, tulis file .xlsx sementara, lalu minta lokasi simpan.
    private fun exportExcel(types: List<ReportType>, from: Calendar, to: Calendar) {
        if (exportJob?.isActive == true || pendingWorkbook != null) return
        val first = date.format(from.time)
        val last = date.format(to.time)
        exportJob = lifecycleScope.launch {
            updateExcelButtonState()
            var temporaryFile: File? = null
            try {
                val reports = types.map { it to fetchReport(it, from, to) }
                withContext(Dispatchers.IO) {
                    val sheets = reports.map { (type, data) -> reportSheet(type, data, first, last) }
                    val file = File.createTempFile("epustaka-laporan-", ".xlsx", cacheDir)
                    temporaryFile = file
                    file.outputStream().use { writeReportWorkbook(it, sheets) }
                }
                pendingWorkbook = checkNotNull(temporaryFile)
                val type = types.singleOrNull()?.key ?: "semua"
                saveExcel.launch("epustaka-$type-${first.take(7)}-${last.take(7)}.xlsx")
                temporaryFile = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                pendingWorkbook = null
                toast(Constants.translateError(error, "Laporan Excel gagal dibuat. Coba lagi."))
            } finally {
                temporaryFile?.delete()
                exportJob = null
                updateExcelButtonState()
            }
        }
        updateExcelButtonState()
    }

    // Konversi JSON laporan menjadi struktur ReportSheet untuk ditulis ke workbook Excel.
    private fun reportSheet(type: ReportType, report: JSONObject, first: String, last: String): ReportSheet {
        val summary = mutableListOf<List<Any?>>()
        val items = report.getJSONArray("metrics")
        repeat(items.length()) { index ->
            val item = items.getJSONObject(index)
            val label = item.getString("label") + if (item.optString("format") == "idr") " (Rp)" else ""
            val value = if (item.isNull("value")) "Belum tersedia" else item.getLong("value")
            summary.add(listOf(label, value))
        }
        val modeNote = when {
            type != ReportType.PLUS -> null
            report.optString("mode") == "sandbox" -> "Mode: Simulasi"
            else -> "Mode: Live"
        }
        val subtitle = listOfNotNull(
            "Periode (WIB): $first s.d. $last",
            modeNote,
            "Dicetak: ${timeWib(System.currentTimeMillis())}"
        ).joinToString("   •   ")
        val rows = report.getJSONArray("rows")
        return ReportSheet(
            name = type.label,
            summary = summary,
            columns = report.getJSONArray("columns").strings(),
            rows = (0 until rows.length()).map { index ->
                rows.getJSONArray(index).strings().mapIndexed { column, value ->
                    if (column in type.numericColumns) value.toLongOrNull() ?: value else value
                }
            },
            title = "E-PUSTAKA  —  LAPORAN ${type.label.uppercase(indonesia)}",
            subtitle = subtitle,
            detailTitle = type.detailTitle,
            currencyColumns = type.currencyColumns,
            statusColumns = type.statusColumns,
            centerColumns = type.centerColumns
        )
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun filteredRows(report: JSONObject): List<List<String>> = report.getJSONArray("rows").let { rows ->
        (0 until rows.length()).map { rows.getJSONArray(it).strings() }.filter { row ->
            query.isBlank() || row.any { it.contains(query.trim(), ignoreCase = true) }
        }
    }

    // Tampilkan pilihan cepat periode laporan (hari ini, 7 hari, bulan ini, atau rentang manual).
    private fun periodDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Pilih periode laporan")
            .setItems(arrayOf("Hari ini", "7 hari terakhir", "Bulan ini", "Pilih rentang tanggal")) { _, choice ->
                if (choice == 3) {
                    pick("Tanggal mulai", start) { from -> pick("Tanggal akhir", end) { to -> setPeriod(from, to) } }
                } else {
                    val from = calendar().apply {
                        if (choice == 1) add(Calendar.DAY_OF_MONTH, -6)
                        if (choice == 2) set(Calendar.DAY_OF_MONTH, 1)
                    }
                    setPeriod(from, calendar())
                }
            }.show()
    }

    private fun setPeriod(from: Calendar, to: Calendar) {
        start = from
        end = to
        index = 0
        load()
    }

    private fun pick(title: String, value: Calendar, selected: (Calendar) -> Unit) {
        DatePickerDialog(this, { _, year, month, day ->
            selected(calendar().apply { set(year, month, day) })
        }, value.get(Calendar.YEAR), value.get(Calendar.MONTH), value.get(Calendar.DAY_OF_MONTH)).apply {
            setTitle(title)
            show()
        }
    }

    private fun calendar(): Calendar = Calendar.getInstance(jakarta, indonesia)
    private fun JSONArray.strings(): List<String> = (0 until length()).map { optString(it) }

    private enum class ReportType(
        val key: String,
        val label: String,
        val detailTitle: String,
        val numericColumns: Set<Int>,
        val currencyColumns: Set<Int>,
        val statusColumns: Set<Int>,
        val centerColumns: Set<Int>
    ) {
        LIBRARY(
            key = "library",
            label = "Perpustakaan",
            detailTitle = "RINCIAN AKTIVITAS BUKU",
            numericColumns = setOf(2),
            currencyColumns = emptySet(),
            statusColumns = setOf(1),
            centerColumns = setOf(1)
        ),
        PLUS(
            key = "plus",
            label = "Langganan & Bayar",
            detailTitle = "RINCIAN TRANSAKSI QRIS & LANGGANAN",
            numericColumns = setOf(3, 4),
            currencyColumns = setOf(3, 4),
            statusColumns = setOf(5),
            centerColumns = setOf(5, 6, 7, 8)
        )
    }
}

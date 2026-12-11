// Halaman status langganan E-Pustaka Plus, pembayaran QRIS, unggah bukti bayar, dan riwayat transaksi.
// Terhubung ke EpustakaApi (/plus, /plus/order, /plus/order/:id/proof, /reader/history) serta membuka SecureReaderActivity dari riwayat baca.
package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import coil.load
import coil.size.Size
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.util.UserMessage
import com.example.perpustakaan2.databinding.ActivityPlusBinding
import com.example.perpustakaan2.databinding.DialogPaymentSuccessBinding
import com.example.perpustakaan2.databinding.DialogUploadProofBinding
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date

class PlusActivity : AppCompatActivity() {
    private data class QrSaveMeta(
        val url: String,
        val total: Long,
        val expiresAt: Long,
        val refCode: String
    )

    private val api = EpustakaApi()
    private lateinit var binding: ActivityPlusBinding
    private var loadJob: Job? = null
    private var selectedQrMeta: QrSaveMeta? = null
    private var loadedQrUrl: String? = null
    private var isPlusActive: Boolean = false
    private var activePrice: Long = 0L

    // Status pelacakan order pending untuk memicu animasi lunas begitu pembayaran selesai
    private var trackedPendingOrderId: String? = null
    private var trackedPendingOrderTotal: Long = 0L
    private var lastKnownEndsAt: Long = 0L
    private var celebratedOrderId: String? = null
    private var successDialog: AlertDialog? = null

    // Status sementara untuk dialog unggah foto bukti pembayaran manual
    private var proofDialog: AlertDialog? = null
    private var proofDialogBinding: DialogUploadProofBinding? = null
    private var selectedProofUri: Uri? = null

    // Launcher pemilih foto dari galeri memakai OpenDocument agar konsisten di semua perangkat Android
    private val pickProofImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {}
        selectedProofUri = uri
        val dialogBinding = proofDialogBinding ?: return@registerForActivityResult
        dialogBinding.tvUploadProofError.visibility = View.GONE
        dialogBinding.layoutProofPlaceholder.visibility = View.GONE
        dialogBinding.ivProofPreview.visibility = View.VISIBLE
        dialogBinding.ivProofPreview.load(uri)
        dialogBinding.btnPickProofImage.text = "Ganti Foto Bukti Pembayaran"
    }

    // Unduh PNG QRIS lalu simpan ke penyimpanan perangkat sebagai kartu QR berlabel nominal dan masa berlaku
    private val saveQr = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val meta = selectedQrMeta
        selectedQrMeta = null
        if (uri != null && meta != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val request = URL(meta.url).openConnection() as HttpURLConnection
                    try {
                        request.instanceFollowRedirects = false
                        request.connectTimeout = 10_000
                        request.readTimeout = 10_000
                        check(request.responseCode == 200)
                        val rawBytes = request.inputStream.use { it.readBytes() }
                        val labeledCard = renderLabeledQrCard(rawBytes, meta)
                        checkNotNull(contentResolver.openOutputStream(uri)).use { out ->
                            if (labeledCard != null) {
                                try {
                                    labeledCard.compress(Bitmap.CompressFormat.PNG, 100, out)
                                } finally {
                                    labeledCard.recycle()
                                }
                            } else {
                                out.write(rawBytes)
                            }
                        }
                    } finally {
                        request.disconnect()
                    }
                }
                Toast.makeText(this@PlusActivity, "Kartu QRIS (${rupiah(meta.total)}) berhasil disimpan.", Toast.LENGTH_SHORT).show()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(this@PlusActivity, "QR gagal disimpan.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Gambar ulang PNG QRIS menjadi kartu lengkap berisi nominal tepat, batas waktu WIB, dan kode referensi agar tidak tertukar di galeri.
    private fun renderLabeledQrCard(rawQrPng: ByteArray, meta: QrSaveMeta): Bitmap? {
        val qrBitmap = BitmapFactory.decodeByteArray(rawQrPng, 0, rawQrPng.size) ?: return null
        return try {
            val width = 760
            val height = 960
            val card = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(card)
            canvas.drawColor(Color.WHITE)

            // Bagian header maroon dengan garis aksen emas di atas kartu
            val headerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#701C2B") }
            canvas.drawRect(0f, 0f, width.toFloat(), 118f, headerPaint)
            val goldLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D4AF37") }
            canvas.drawRect(0f, 118f, width.toFloat(), 126f, goldLinePaint)

            val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = 36f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("E-PUSTAKA PLUS · QRIS", width / 2f, 74f, titlePaint)

            // Tampilkan nominal tepat berukuran besar supaya pengguna tidak salah memindai QR lama
            val amountPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#701C2B")
                textSize = 52f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText(rupiah(meta.total), width / 2f, 200f, amountPaint)

            val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#6B5457")
                textSize = 24f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("Transfer tepat sesuai nominal di atas", width / 2f, 238f, hintPaint)

            // Matikan filter bitmap supaya modul QR tetap tajam dengan ruang kosong putih di sekelilingnya
            val qrSize = 540
            val left = (width - qrSize) / 2
            val top = 274
            val qrPaint = Paint().apply { isFilterBitmap = false }
            canvas.drawBitmap(qrBitmap, null, Rect(left, top, left + qrSize, top + qrSize), qrPaint)

            // Catatan batas waktu berlaku dan kode referensi APIQris di bawah QR
            val footerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#2D1B1E")
                textSize = 24f
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                textAlign = Paint.Align.CENTER
            }
            val expiryLabel = if (meta.expiresAt > 0L) "Berlaku hingga ${timeWib(meta.expiresAt)}" else "QRIS Sekali Pakai"
            canvas.drawText(expiryLabel, width / 2f, 872f, footerPaint)

            val refPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.parseColor("#6B5457")
                textSize = 21f
                textAlign = Paint.Align.CENTER
            }
            canvas.drawText("Ref: ${meta.refCode}", width / 2f, 912f, refPaint)
            card
        } finally {
            qrBitmap.recycle()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlusBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            insets
        }

        binding.btnBackPlus.setOnClickListener { finish() }
        binding.btnRefreshPlus.setOnClickListener { refresh() }
        binding.btnRetryPlus.setOnClickListener { refresh() }
        binding.swipePlus.setColorSchemeColors(getColor(R.color.primary))
        binding.swipePlus.setOnRefreshListener { refresh() }
        binding.cardPlusReadingHistory.setOnClickListener { showReadingHistory(isPlusActive) }
    }

    override fun onStart() {
        super.onStart()
        refresh(checkId = trackedPendingOrderId, manualCheck = trackedPendingOrderId != null)
    }

    override fun onStop() {
        loadJob?.cancel()
        successDialog?.dismiss()
        successDialog = null
        super.onStop()
    }

    override fun onDestroy() {
        proofDialog?.dismiss()
        proofDialog = null
        proofDialogBinding = null
        super.onDestroy()
    }

    // Muat ulang status Plus (opsional buat order baru atau cek manual), lalu polling order aktif tiap 3 detik sampai berubah.
    private fun refresh(createAtPrice: Long? = null, checkId: String? = null, manualCheck: Boolean = false) {
        loadJob?.cancel()
        if (binding.layoutPlusBody.visibility != View.VISIBLE) {
            binding.layoutPlusLoading.visibility = View.VISIBLE
            binding.layoutPlusError.visibility = View.GONE
        }
        binding.btnStartQrisCheckout.isEnabled = false
        binding.btnCheckStatus.isEnabled = false
        binding.btnContinueQr.isEnabled = false
        if (manualCheck) {
            binding.btnCheckStatus.text = "Mengecek..."
        }

        loadJob = lifecycleScope.launch {
            try {
                if (createAtPrice != null) api.post("/plus/order", JSONObject().put("expectedPrice", createAtPrice))
                if (checkId != null) {
                    if (trackedPendingOrderId == null) trackedPendingOrderId = checkId
                    val suffix = if (manualCheck) "?manual=1" else ""
                    api.get("/plus/order/$checkId$suffix")
                }
                var state = api.get("/plus")
                if (state.optBoolean("admin")) {
                    finish()
                    return@launch
                }
                render(state)
                if (manualCheck) {
                    binding.btnCheckStatus.text = "Cek status"
                }
                binding.swipePlus.isRefreshing = false
                binding.btnStartQrisCheckout.isEnabled = true
                binding.btnCheckStatus.isEnabled = true
                binding.btnContinueQr.isEnabled = true

                // Selama masih ada tagihan QRIS aktif, cek status ke server tiap 3 detik
                while (state.optJSONObject("current") != null) {
                    val order = state.getJSONObject("current")
                    val orderId = order.getString("id")
                    delay(3_000)
                    try {
                        val latestOrder = api.get("/plus/order/$orderId")
                        val changed = latestOrder.optString("status") != order.optString("status") ||
                            latestOrder.optString("qrUrl") != order.optString("qrUrl") ||
                            latestOrder.optLong("totalAmount") != order.optLong("totalAmount")
                        if (changed) {
                            state = api.get("/plus")
                            render(state)
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        // Coba lagi pada siklus berikutnya tanpa menutup kode QR yang sedang tampil
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                binding.layoutPlusLoading.visibility = View.GONE
                binding.layoutPlusBody.visibility = View.GONE
                binding.layoutPlusError.visibility = View.VISIBLE
                binding.tvPlusError.text = Constants.translateError(error, "Status langganan belum bisa dimuat. Coba lagi.")
            } finally {
                binding.swipePlus.isRefreshing = false
                binding.btnStartQrisCheckout.isEnabled = true
                binding.btnCheckStatus.isEnabled = true
                binding.btnCheckStatus.text = "Cek status"
                binding.btnContinueQr.isEnabled = true
            }
        }
    }

    // Perbarui seluruh tampilan halaman Plus dari respons GET /plus
    private fun render(state: JSONObject) {
        binding.layoutPlusLoading.visibility = View.GONE
        binding.layoutPlusError.visibility = View.GONE
        binding.layoutPlusBody.visibility = View.VISIBLE

        val price = state.optLong("price")
        activePrice = price
        val end = state.optLong("endsAt")
        val serverNow = state.optLong("serverNow")
        val active = end > serverNow
        isPlusActive = active

        val current = state.optJSONObject("current")
        val history = state.optJSONArray("history")
        val sandbox = state.optString("mode") == "sandbox"

        // Deteksi perpindahan order dari pending menjadi lunas agar dialog sukses tampil sekali
        checkPaymentCompletedAndCelebrate(current, history, active, end)

        // Simpan ID order pending aktif untuk bahan perbandingan pada polling berikutnya
        if (current != null) {
            trackedPendingOrderId = current.optString("id").takeIf { it.isNotBlank() }
            val base = current.optLong("amount")
            trackedPendingOrderTotal = current.optLong("totalAmount", base)
        }
        lastKnownEndsAt = end

        // Tampilkan kartu status keanggotaan Plus
        renderMembershipPass(price, active, end, hasPendingOrder = current != null)

        // Tampilkan banner pengingat saat backend berjalan di mode sandbox
        binding.cardPlusSandbox.visibility = if (sandbox) View.VISIBLE else View.GONE

        // Pilih blok tampilan: tagihan QRIS aktif, tombol checkout, atau info checkout nonaktif
        when {
            current != null -> {
                binding.btnStartQrisCheckout.visibility = View.GONE
                binding.cardCheckoutDisabled.visibility = View.GONE
                binding.cardQrisOrder.visibility = View.VISIBLE
                showOrder(current, sandbox)
            }
            state.optBoolean("checkoutEnabled") -> {
                binding.cardQrisOrder.visibility = View.GONE
                binding.cardCheckoutDisabled.visibility = View.GONE
                binding.btnStartQrisCheckout.visibility = View.VISIBLE
                binding.btnStartQrisCheckout.text = if (active) "Perpanjang dengan QRIS" else "Bayar dengan QRIS"
                binding.btnStartQrisCheckout.setOnClickListener {
                    refresh(createAtPrice = price)
                }
            }
            else -> {
                binding.cardQrisOrder.visibility = View.GONE
                binding.btnStartQrisCheckout.visibility = View.GONE
                binding.cardCheckoutDisabled.visibility = View.VISIBLE
            }
        }

        // Tampilkan daftar riwayat transaksi QRIS sebelumnya
        renderTransactionHistory(history)
    }

    // Cek apakah order pending yang tadi dipantau sudah berubah jadi lunas atau masa aktif bertambah.
    private fun checkPaymentCompletedAndCelebrate(
        current: JSONObject?,
        history: JSONArray?,
        active: Boolean,
        endsAt: Long
    ) {
        val pendingId = trackedPendingOrderId ?: return
        if (current != null) return // Masih menunggu pembayaran

        var paidOrder: JSONObject? = null
        if (history != null) {
            for (i in 0 until history.length()) {
                val item = history.getJSONObject(i)
                if (item.optString("id") == pendingId && item.optString("status") == "paid") {
                    paidOrder = item
                    break
                }
            }
        }

        val membershipExtended = active && endsAt > lastKnownEndsAt && lastKnownEndsAt >= 0L
        if (paidOrder != null || membershipExtended) {
            val orderKey = paidOrder?.optString("id") ?: pendingId
            if (celebratedOrderId != orderKey) {
                celebratedOrderId = orderKey
                val paidAmount = paidOrder?.optLong("totalAmount", paidOrder.optLong("amount"))
                    ?.takeIf { it > 0 } ?: trackedPendingOrderTotal.takeIf { it > 0 } ?: activePrice
                showPaymentSuccessDialog(paidAmount, endsAt)
            }
        }
        trackedPendingOrderId = null
        trackedPendingOrderTotal = 0L
    }

    // Tampilkan dialog konfirmasi pembayaran lunas dengan animasi centang dan rincian masa aktif.
    private fun showPaymentSuccessDialog(paidAmount: Long, endsAt: Long) {
        if (isFinishing || isDestroyed) return
        successDialog?.dismiss()

        val dialogBinding = DialogPaymentSuccessBinding.inflate(layoutInflater)
        dialogBinding.tvSuccessAmount.text = if (paidAmount > 0) rupiah(paidAmount) else "-"
        if (endsAt > 0L) {
            dialogBinding.rowSuccessExpiry.visibility = View.VISIBLE
            dialogBinding.tvSuccessExpiry.text = timeWib(endsAt)
        } else {
            dialogBinding.rowSuccessExpiry.visibility = View.GONE
        }

        // Siapkan posisi awal sebelum animasi fade-in rincian struk dijalankan
        dialogBinding.layoutSuccessDetails.alpha = 0f
        dialogBinding.layoutSuccessDetails.translationY = dp(14).toFloat()

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        dialogBinding.btnPaymentSuccessDone.setOnClickListener {
            dialog.dismiss()
        }

        dialog.setOnShowListener {
            binding.root.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            dialogBinding.animatedCheckmark.play()
            dialogBinding.layoutSuccessDetails.animate()
                .alpha(1f)
                .translationY(0f)
                .setStartDelay(140L)
                .setDuration(260L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        }

        successDialog = dialog
        dialog.show()
    }

    private fun renderMembershipPass(price: Long, active: Boolean, endsAt: Long, hasPendingOrder: Boolean) {
        if (active) {
            binding.badgePlusStatus.setBackgroundResource(R.drawable.bg_badge_success)
            binding.ivPlusStatusIcon.setImageResource(R.drawable.ic_check_circle)
            binding.ivPlusStatusIcon.imageTintList = ContextCompat.getColorStateList(this, R.color.success)
            binding.tvPlusStatusPill.setTextColor(getColor(R.color.success))
            binding.tvPlusStatusPill.text = "Keanggotaan Aktif"
            binding.tvPlusHeadline.text = "E-Pustaka Plus Aktif"
            binding.tvPlusSubtitle.text = "Seluruh koleksi digital dapat langsung Anda baca tanpa menunggu antrean."
            binding.layoutPlusExpiry.visibility = View.VISIBLE
            binding.tvPlusExpiry.text = "Aktif hingga ${timeWib(endsAt)}"
            binding.cardMembershipPass.strokeColor = getColor(R.color.success)
        } else {
            binding.badgePlusStatus.setBackgroundResource(R.drawable.bg_badge_gold)
            binding.ivPlusStatusIcon.setImageResource(R.drawable.ic_star)
            binding.ivPlusStatusIcon.imageTintList = ContextCompat.getColorStateList(this, R.color.primary_dark)
            binding.tvPlusStatusPill.setTextColor(getColor(R.color.primary_dark))
            binding.tvPlusStatusPill.text = "Paket 30 Hari"
            binding.tvPlusHeadline.text = "Baca langsung tanpa antre"
            binding.tvPlusSubtitle.text = "Baca seluruh koleksi digital melalui E-Pustaka selama masa aktif."
            binding.layoutPlusExpiry.visibility = View.GONE
            binding.cardMembershipPass.strokeColor = getColor(R.color.gold_border)
        }

        if (price > 0) {
            binding.layoutPlusPriceRow.visibility = View.VISIBLE
            binding.tvPlusPrice.text = rupiah(price)
        } else {
            binding.layoutPlusPriceRow.visibility = View.GONE
        }

        binding.layoutPlusBenefits.visibility = if (hasPendingOrder) View.GONE else View.VISIBLE
    }

    // Render detail order QRIS aktif: gambar QR, batas waktu, tombol simpan QR, cek status, dan status bukti bayar.
    private fun showOrder(order: JSONObject, sandbox: Boolean) {
        val statusCode = order.optString("status")
        val orderId = order.getString("id")
        val providerId = order.optString("providerId")
        val base = order.optLong("amount")
        val total = order.optLong("totalAmount", base)
        val expiresAt = order.optLong("expiresAt")
        val isExpired = expiresAt > 0L && System.currentTimeMillis() >= expiresAt
        val effectiveStatusCode = if (isExpired && statusCode == "pending") "expired" else statusCode
        val statusLabel = status(effectiveStatusCode)

        val shortRef = providerId.takeIf { it.isNotBlank() }?.take(8) ?: orderId.takeLast(8)
        binding.tvOrderId.text = if (providerId.isNotBlank()) {
            "ID: $orderId\nRef APIQris: $shortRef · Terdaftar"
        } else {
            "ID: $orderId"
        }
        binding.tvOrderStatusBadge.text = statusLabel
        val (badgeBg, badgeColor) = statusStyle(effectiveStatusCode)
        binding.tvOrderStatusBadge.setBackgroundResource(badgeBg)
        binding.tvOrderStatusBadge.setTextColor(getColor(badgeColor))

        binding.tvOrderTotal.text = rupiah(total)
        binding.tvUniqueCodeHint.visibility = if (base != total) View.VISIBLE else View.GONE
        binding.tvOrderExpiry.text = when {
            isExpired -> "Kode QR telah kedaluwarsa. Jangan dibayar."
            expiresAt > 0L -> "Berlaku hingga ${timeWib(expiresAt)}"
            else -> ""
        }

        val url = if (isExpired) null else paymentQrUrl(order.optString("qrUrl"))
        if (url != null) {
            binding.cardQrFrame.visibility = View.VISIBLE
            if (loadedQrUrl != url) {
                binding.ivQrCode.setImageDrawable(null)
                binding.layoutQrLoading.visibility = View.VISIBLE
                binding.pbQrLoading.visibility = View.VISIBLE
                binding.tvQrStatus.text = "Memuat kode QRIS..."
                binding.ivQrCode.visibility = View.INVISIBLE
            }
            binding.ivQrCode.contentDescription = "Kode QRIS ${rupiah(total)}"
            binding.ivQrCode.load(url) {
                size(Size.ORIGINAL)
                listener(
                    onSuccess = { _, _ ->
                        loadedQrUrl = url
                        binding.layoutQrLoading.visibility = View.GONE
                        binding.ivQrCode.visibility = View.VISIBLE
                    },
                    onError = { _, _ ->
                        loadedQrUrl = null
                        binding.layoutQrLoading.visibility = View.VISIBLE
                        binding.pbQrLoading.visibility = View.GONE
                        binding.ivQrCode.visibility = View.INVISIBLE
                        binding.tvQrStatus.text = "QR gagal dimuat. Tekan Cek status untuk memuat ulang."
                    }
                )
            }

            binding.tvQrInstructions.visibility = View.VISIBLE
            binding.tvQrInstructions.text = if (sandbox) {
                "Gunakan simulator dari penyedia untuk menguji pembayaran ini."
            } else {
                "Transfer tepat ${rupiah(total)}. Simpan QR untuk membayar via galeri, atau pindai langsung. Jika sudah bayar tetapi status belum berubah, tekan Cek status atau hubungi Admin dengan ID pesanan di atas."
            }
            binding.btnSaveQr.visibility = View.VISIBLE
            binding.btnSaveQr.setOnClickListener {
                selectedQrMeta = QrSaveMeta(url, total, expiresAt, shortRef)
                val stamp = SimpleDateFormat("ddMM-HHmm", indonesia).apply { timeZone = jakarta }.format(Date())
                saveQr.launch("epustaka-qris-Rp$total-$stamp.png")
            }
            binding.btnContinueQr.visibility = View.GONE
        } else {
            loadedQrUrl = null
            binding.ivQrCode.setImageDrawable(null)
            binding.cardQrFrame.visibility = View.GONE
            binding.btnSaveQr.visibility = View.GONE
            if (isExpired) {
                binding.tvQrInstructions.visibility = View.VISIBLE
                binding.tvQrInstructions.text = "Tagihan QRIS ini sudah kedaluwarsa. Buat QR baru sebelum membayar."
                binding.btnContinueQr.visibility = View.VISIBLE
                binding.btnContinueQr.text = "Buat QR Baru"
                binding.btnContinueQr.setOnClickListener {
                    refresh(createAtPrice = activePrice.takeIf { it > 0L } ?: base)
                }
            } else if (statusCode == "creating") {
                binding.tvQrInstructions.visibility = View.GONE
                binding.btnContinueQr.visibility = View.VISIBLE
                binding.btnContinueQr.text = "Lanjutkan pembuatan QR"
                binding.btnContinueQr.setOnClickListener {
                    refresh(createAtPrice = order.getLong("amount"))
                }
            } else {
                binding.tvQrInstructions.visibility = View.GONE
                binding.btnContinueQr.visibility = View.GONE
            }
        }

        val checkParams = binding.btnCheckStatus.layoutParams as? LinearLayout.LayoutParams
        checkParams?.marginStart = if (url != null) dp(6) else 0
        binding.btnCheckStatus.layoutParams = checkParams

        binding.btnCheckStatus.setOnClickListener {
            refresh(checkId = orderId, manualCheck = true)
        }

        // Banner status verifikasi bukti pembayaran manual dan tombol unggah/ganti foto
        val proofUploadedAt = order.optLong("proofUploadedAt")
        val proofRejectedReason = order.optString("proofRejectedReason").trim()
        when {
            proofRejectedReason.isNotEmpty() -> {
                binding.cardProofStatusBanner.visibility = View.VISIBLE
                binding.cardProofStatusBanner.setCardBackgroundColor(getColor(R.color.error_container))
                binding.cardProofStatusBanner.strokeColor = getColor(R.color.error)
                binding.tvProofStatusBanner.setTextColor(getColor(R.color.error))
                binding.tvProofStatusBanner.text =
                    "Bukti pembayaran ditolak admin: $proofRejectedReason\nSilakan unggah ulang foto bukti yang sesuai."
                binding.btnUploadProof.text = "Unggah Ulang Bukti Pembayaran"
            }
            proofUploadedAt > 0L -> {
                binding.cardProofStatusBanner.visibility = View.VISIBLE
                binding.cardProofStatusBanner.setCardBackgroundColor(getColor(R.color.gold_star_light))
                binding.cardProofStatusBanner.strokeColor = getColor(R.color.gold_border)
                binding.tvProofStatusBanner.setTextColor(getColor(R.color.primary_dark))
                binding.tvProofStatusBanner.text =
                    "Bukti pembayaran terkirim (${timeWib(proofUploadedAt)}). Menunggu verifikasi admin."
                binding.btnUploadProof.text = "Ganti Foto Bukti Pembayaran"
            }
            else -> {
                binding.cardProofStatusBanner.visibility = View.GONE
                binding.btnUploadProof.text = "Sudah bayar tapi belum terupdate? Unggah Bukti"
            }
        }
        binding.btnUploadProof.visibility = View.VISIBLE
        binding.btnUploadProof.setOnClickListener {
            showUploadProofDialog(orderId, total, order.optString("proofNote"))
        }
    }

    // Buka dialog unggah foto bukti transfer untuk verifikasi manual oleh admin.
    private fun showUploadProofDialog(orderId: String, totalAmount: Long, existingNote: String = "") {
        if (isFinishing || isDestroyed) return
        proofDialog?.dismiss()
        selectedProofUri = null

        val dialogBinding = DialogUploadProofBinding.inflate(layoutInflater)
        proofDialogBinding = dialogBinding
        dialogBinding.tvUploadProofAmount.text = "Total tagihan: ${rupiah(totalAmount)}"
        dialogBinding.tvUploadProofOrderId.text = "Pesanan: $orderId"
        if (existingNote.isNotBlank()) dialogBinding.etProofNote.setText(existingNote)

        val dialog = MaterialAlertDialogBuilder(this)
            .setView(dialogBinding.root)
            .setCancelable(true)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        dialog.setOnDismissListener {
            if (proofDialogBinding === dialogBinding) proofDialogBinding = null
            if (proofDialog === dialog) proofDialog = null
        }

        dialogBinding.btnCloseUploadProof.setOnClickListener { dialog.dismiss() }
        dialogBinding.btnCancelUploadProof.setOnClickListener { dialog.dismiss() }
        dialogBinding.cardProofPreview.setOnClickListener { pickProofImage.launch(arrayOf("image/*")) }
        dialogBinding.btnPickProofImage.setOnClickListener { pickProofImage.launch(arrayOf("image/*")) }

        dialogBinding.btnSubmitUploadProof.setOnClickListener {
            val uri = selectedProofUri
            if (uri == null) {
                dialogBinding.tvUploadProofError.text = "Pilih foto bukti pembayaran terlebih dahulu."
                dialogBinding.tvUploadProofError.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val note = dialogBinding.etProofNote.text?.toString()?.trim().orEmpty()
            dialogBinding.tvUploadProofError.visibility = View.GONE
            dialogBinding.btnSubmitUploadProof.isEnabled = false
            dialogBinding.btnPickProofImage.isEnabled = false
            dialogBinding.btnCancelUploadProof.isEnabled = false
            dialogBinding.btnSubmitUploadProof.text = "Mengunggah..."

            lifecycleScope.launch {
                try {
                    val jpegBytes = withContext(Dispatchers.IO) { compressUriToJpeg(uri) }
                    api.uploadPaymentProof(orderId, jpegBytes, note)
                    dialog.dismiss()
                    Toast.makeText(
                        this@PlusActivity,
                        "Bukti pembayaran terkirim! Admin akan segera memverifikasi.",
                        Toast.LENGTH_LONG
                    ).show()
                    refresh()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e("PlusActivity", "Gagal mengunggah bukti pembayaran untuk $orderId", error)
                    dialogBinding.tvUploadProofError.text =
                        Constants.translateError(error, "Gagal mengunggah bukti pembayaran. Coba lagi.")
                    dialogBinding.tvUploadProofError.visibility = View.VISIBLE
                    dialogBinding.btnSubmitUploadProof.isEnabled = true
                    dialogBinding.btnPickProofImage.isEnabled = true
                    dialogBinding.btnCancelUploadProof.isEnabled = true
                    dialogBinding.btnSubmitUploadProof.text = "Kirim ke Admin"
                }
            }
        }

        proofDialog = dialog
        dialog.show()
    }

    // Salin foto pilihan ke file sementara lalu perkecil maksimal 1280px dan kompres ke JPEG kualitas 82.
    private fun compressUriToJpeg(uri: Uri): ByteArray {
        val maxSide = 1280
        val tempFile = File.createTempFile("epustaka-proof-", ".img", cacheDir)
        try {
            val copied = contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw UserMessage("Foto tidak dapat dibaca. Coba pilih foto lain.")
            if (copied <= 0L || tempFile.length() <= 0L) {
                throw UserMessage("Berkas foto kosong. Pilih foto lain.")
            }

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(tempFile.absolutePath, bounds)

            val decoded = if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                var sample = 1
                while (bounds.outWidth / sample > maxSide * 2 || bounds.outHeight / sample > maxSide * 2) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(
                    tempFile.absolutePath,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    }
                )
            } else {
                null
            } ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(tempFile)) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = maxOf(info.size.width, info.size.height)
                    if (longest > maxSide) {
                        val scale = maxSide.toFloat() / longest.toFloat()
                        decoder.setTargetSize(
                            (info.size.width * scale).toInt().coerceAtLeast(1),
                            (info.size.height * scale).toInt().coerceAtLeast(1)
                        )
                    }
                }
            } else {
                null
            } ?: throw UserMessage("Format foto tidak didukung. Pilih foto screenshot JPG atau PNG.")

            val finalBitmap = try {
                val longest = maxOf(decoded.width, decoded.height)
                if (longest > maxSide) {
                    val scale = maxSide.toFloat() / longest.toFloat()
                    Bitmap.createScaledBitmap(
                        decoded,
                        (decoded.width * scale).toInt().coerceAtLeast(1),
                        (decoded.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    decoded
                }
            } catch (e: Exception) {
                decoded.recycle()
                throw e
            }

            return try {
                val out = ByteArrayOutputStream()
                val ok = finalBitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                val bytes = out.toByteArray()
                if (!ok || bytes.size < 4 || bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) {
                    throw UserMessage("Foto gagal diproses. Coba pilih foto lain.")
                }
                bytes
            } finally {
                if (finalBitmap !== decoded) finalBitmap.recycle()
                decoded.recycle()
            }
        } finally {
            tempFile.delete()
        }
    }

    // Bangun daftar kartu riwayat transaksi QRIS beserta tombol kirim bukti untuk order yang belum lunas.
    private fun renderTransactionHistory(history: JSONArray?) {
        binding.layoutTransactionHistory.removeAllViews()
        if (history == null || history.length() == 0) {
            binding.tvHistorySectionTitle.visibility = View.GONE
            return
        }

        binding.tvHistorySectionTitle.visibility = View.VISIBLE
        for (i in 0 until history.length()) {
            val order = history.getJSONObject(i)
            val statusCode = order.optString("status")
            val total = order.optLong("totalAmount", order.optLong("amount"))
            val createdAt = order.optLong("createdAt")
            val (badgeBg, badgeColor) = statusStyle(statusCode)

            val orderId = order.optString("id")
            val proofUploadedAt = order.optLong("proofUploadedAt")
            val proofRejectedReason = order.optString("proofRejectedReason").trim()
            val canUploadFromHistory = orderId.startsWith("ep-") &&
                statusCode != "paid" && statusCode != "refunded"

            val wrapper = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val left = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            left.addView(TextView(this).apply {
                text = rupiah(total)
                textSize = 15f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(R.color.text_primary))
            })
            left.addView(TextView(this).apply {
                text = timeWib(createdAt)
                textSize = 12f
                setTextColor(getColor(R.color.text_secondary))
                setPadding(0, dp(2), 0, 0)
            })

            val statusBadge = TextView(this).apply {
                text = status(statusCode)
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(getColor(badgeColor))
                setBackgroundResource(badgeBg)
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }

            row.addView(left, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(12) })
            row.addView(statusBadge, LinearLayout.LayoutParams(-2, -2))
            wrapper.addView(row, LinearLayout.LayoutParams(-1, -2))

            if (canUploadFromHistory) {
                if (proofRejectedReason.isNotEmpty()) {
                    wrapper.addView(TextView(this).apply {
                        text = "Bukti ditolak: $proofRejectedReason"
                        textSize = 11.5f
                        setTextColor(getColor(R.color.error))
                        setPadding(0, dp(8), 0, 0)
                    })
                } else if (proofUploadedAt > 0L) {
                    wrapper.addView(TextView(this).apply {
                        text = "Bukti terkirim (${timeWib(proofUploadedAt)}) · Menunggu verifikasi admin"
                        textSize = 11.5f
                        setTextColor(getColor(R.color.primary_dark))
                        setPadding(0, dp(8), 0, 0)
                    })
                }
                val historyProofBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                    text = when {
                        proofRejectedReason.isNotEmpty() -> "Unggah Ulang Bukti"
                        proofUploadedAt > 0L -> "Ganti Bukti Pembayaran"
                        else -> "Sudah bayar? Kirim Bukti"
                    }
                    textSize = 12f
                    isAllCaps = false
                    cornerRadius = dp(10)
                    setTextColor(getColor(R.color.primary))
                    strokeColor = android.content.res.ColorStateList.valueOf(getColor(R.color.outline))
                    strokeWidth = dp(1)
                    setOnClickListener {
                        showUploadProofDialog(orderId, total, order.optString("proofNote"))
                    }
                }
                wrapper.addView(historyProofBtn, LinearLayout.LayoutParams(-1, dp(40)).apply { topMargin = dp(8) })
            }

            val card = MaterialCardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = getColor(R.color.outline)
                setCardBackgroundColor(getColor(R.color.surface))
                addView(wrapper, LinearLayout.LayoutParams(-1, -2))
            }
            val lp = LinearLayout.LayoutParams(-1, -2).apply {
                if (i > 0) topMargin = dp(10)
            }
            binding.layoutTransactionHistory.addView(card, lp)
        }
    }

    // Ambil daftar buku yang pernah dibaca di mode Plus lalu tampilkan dialog untuk melanjutkan membaca.
    private fun showReadingHistory(active: Boolean) = lifecycleScope.launch {
        try {
            val records = api.get("/reader/history").getJSONArray("books")
            val titles = Array(records.length()) { i ->
                val book = records.getJSONObject(i)
                "${book.getString("title")} · Halaman ${book.getInt("page")}"
            }
            val dialog = MaterialAlertDialogBuilder(this@PlusActivity)
                .setTitle("Riwayat baca Plus")
                .setNegativeButton("Tutup", null)
            if (titles.isEmpty()) {
                dialog.setMessage("Belum ada riwayat baca.")
            } else {
                dialog.setItems(titles) { _, i ->
                    val book = records.getJSONObject(i)
                    startActivity(
                        SecureReaderActivity.open(
                            this@PlusActivity,
                            book.getString("id"),
                            if (active) "plus" else "preview",
                            book.getInt("page")
                        )
                    )
                }
            }
            dialog.show()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Toast.makeText(this@PlusActivity, Constants.translateError(error, "Riwayat baca belum bisa dimuat. Coba lagi."), Toast.LENGTH_SHORT).show()
        }
    }

    private fun statusStyle(code: String): Pair<Int, Int> = when (code) {
        "paid" -> R.drawable.bg_badge_success to R.color.success
        "expired", "failed" -> R.drawable.bg_badge_error to R.color.error
        "refunded" -> R.drawable.bg_badge_neutral to R.color.text_secondary
        else -> R.drawable.bg_badge_gold to R.color.primary_dark
    }

    private fun status(value: String) = when (value) {
        "paid" -> "Lunas"
        "expired" -> "Kedaluwarsa"
        "failed" -> "Gagal"
        "refunded" -> "Dana dikembalikan"
        "creating" -> "Menyiapkan QR"
        "syncing" -> "Sedang disinkronkan"
        else -> "Menunggu pembayaran"
    }
}

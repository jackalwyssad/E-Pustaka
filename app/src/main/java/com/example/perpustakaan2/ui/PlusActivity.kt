package com.example.perpustakaan2.ui

import com.example.perpustakaan2.util.Constants
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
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
import com.example.perpustakaan2.databinding.ActivityPlusBinding
import com.example.perpustakaan2.databinding.DialogPaymentSuccessBinding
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
import java.net.HttpURLConnection
import java.net.URL

class PlusActivity : AppCompatActivity() {
    private val api = EpustakaApi()
    private lateinit var binding: ActivityPlusBinding
    private var loadJob: Job? = null
    private var selectedQr: String? = null
    private var loadedQrUrl: String? = null
    private var isPlusActive: Boolean = false
    private var activePrice: Long = 0L

    // Payment completion animation state
    private var trackedPendingOrderId: String? = null
    private var trackedPendingOrderTotal: Long = 0L
    private var lastKnownEndsAt: Long = 0L
    private var celebratedOrderId: String? = null
    private var successDialog: AlertDialog? = null

    private val saveQr = registerForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val qr = selectedQr
        selectedQr = null
        if (uri != null && qr != null) lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val request = URL(qr).openConnection() as HttpURLConnection
                    try {
                        request.instanceFollowRedirects = false
                        request.connectTimeout = 10_000
                        request.readTimeout = 10_000
                        check(request.responseCode == 200)
                        val image = request.inputStream.use { it.readBytes() }
                        checkNotNull(contentResolver.openOutputStream(uri)).use { it.write(image) }
                    } finally {
                        request.disconnect()
                    }
                }
                Toast.makeText(this@PlusActivity, "Kode QRIS berhasil disimpan.", Toast.LENGTH_SHORT).show()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(this@PlusActivity, "QR gagal disimpan.", Toast.LENGTH_SHORT).show()
            }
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
                        // Retry on next tick without dismissing the active QR code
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

        // Detect transition from pending QR order -> paid!
        checkPaymentCompletedAndCelebrate(current, history, active, end)

        // Remember current pending order so next poll/check detects completion
        if (current != null) {
            trackedPendingOrderId = current.optString("id").takeIf { it.isNotBlank() }
            val base = current.optLong("amount")
            trackedPendingOrderTotal = current.optLong("totalAmount", base)
        }
        lastKnownEndsAt = end

        // Render Hero Membership Pass Card
        renderMembershipPass(price, active, end, hasPendingOrder = current != null)

        // Sandbox Banner
        binding.cardPlusSandbox.visibility = if (sandbox) View.VISIBLE else View.GONE

        // Checkout / Active QRIS Order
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

        // Render Transaction History
        renderTransactionHistory(history)
    }

    private fun checkPaymentCompletedAndCelebrate(
        current: JSONObject?,
        history: JSONArray?,
        active: Boolean,
        endsAt: Long
    ) {
        val pendingId = trackedPendingOrderId ?: return
        if (current != null) return // Still pending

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

        // Prepare entrance animation for receipt content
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

    private fun showOrder(order: JSONObject, sandbox: Boolean) {
        val statusCode = order.optString("status")
        val statusLabel = status(statusCode)
        val orderId = order.getString("id")
        val base = order.optLong("amount")
        val total = order.optLong("totalAmount", base)
        val expiresAt = order.optLong("expiresAt")

        binding.tvOrderId.text = "ID: $orderId"
        binding.tvOrderStatusBadge.text = statusLabel
        val (badgeBg, badgeColor) = statusStyle(statusCode)
        binding.tvOrderStatusBadge.setBackgroundResource(badgeBg)
        binding.tvOrderStatusBadge.setTextColor(getColor(badgeColor))

        binding.tvOrderTotal.text = rupiah(total)
        binding.tvUniqueCodeHint.visibility = if (base != total) View.VISIBLE else View.GONE
        binding.tvOrderExpiry.text = if (expiresAt > 0L) "Berlaku hingga ${timeWib(expiresAt)}" else ""

        val url = paymentQrUrl(order.optString("qrUrl"))
        if (url != null) {
            binding.cardQrFrame.visibility = View.VISIBLE
            if (loadedQrUrl != url) {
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
                "Simpan QR untuk membayar melalui fitur galeri, atau pindai dari perangkat lain."
            }
            binding.btnSaveQr.visibility = View.VISIBLE
            binding.btnSaveQr.setOnClickListener {
                selectedQr = url
                saveQr.launch("epustaka-qris.png")
            }
            binding.btnContinueQr.visibility = View.GONE
        } else {
            loadedQrUrl = null
            binding.cardQrFrame.visibility = View.GONE
            binding.tvQrInstructions.visibility = View.GONE
            binding.btnSaveQr.visibility = View.GONE
            if (statusCode == "creating") {
                binding.btnContinueQr.visibility = View.VISIBLE
                binding.btnContinueQr.setOnClickListener {
                    refresh(createAtPrice = order.getLong("amount"))
                }
            } else {
                binding.btnContinueQr.visibility = View.GONE
            }
        }

        val checkParams = binding.btnCheckStatus.layoutParams as? LinearLayout.LayoutParams
        checkParams?.marginStart = if (url != null) dp(6) else 0
        binding.btnCheckStatus.layoutParams = checkParams

        binding.btnCheckStatus.setOnClickListener {
            refresh(checkId = orderId, manualCheck = true)
        }
    }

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

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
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

            val card = MaterialCardView(this).apply {
                radius = dp(16).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = getColor(R.color.outline)
                setCardBackgroundColor(getColor(R.color.surface))
                addView(row, LinearLayout.LayoutParams(-1, -2))
            }
            val lp = LinearLayout.LayoutParams(-1, -2).apply {
                if (i > 0) topMargin = dp(10)
            }
            binding.layoutTransactionHistory.addView(card, lp)
        }
    }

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

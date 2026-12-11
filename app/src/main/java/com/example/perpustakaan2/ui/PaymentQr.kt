package com.example.perpustakaan2.ui

// Validasi allowlist URL gambar QRIS agar aplikasi hanya memuat QR dari domain pembayaran resmi
// (Midtrans Sandbox atau APIQris). Tidak memakai layout XML; dipanggil oleh PlusActivity sebelum memuat gambar QR.
private val liveApiQrisImage = Regex(
    """https://app\.apiqris\.com/api/public/invoices/[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/qr\.png"""
)

// Kembalikan URL jika cocok dengan host QRIS resmi yang diizinkan, atau null jika tidak valid.
internal fun paymentQrUrl(url: String): String? = url.takeIf {
    it.startsWith("https://api.sandbox.midtrans.com/v2/qris/") ||
        it.startsWith("https://app.apiqris.com/v1/qr/") || liveApiQrisImage.matches(it)
}

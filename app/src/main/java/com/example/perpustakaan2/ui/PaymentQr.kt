package com.example.perpustakaan2.ui

private val liveApiQrisImage = Regex(
    """https://app\.apiqris\.com/api/public/invoices/[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}/qr\.png"""
)

internal fun paymentQrUrl(url: String): String? = url.takeIf {
    it.startsWith("https://api.sandbox.midtrans.com/v2/qris/") ||
        it.startsWith("https://app.apiqris.com/v1/qr/") || liveApiQrisImage.matches(it)
}

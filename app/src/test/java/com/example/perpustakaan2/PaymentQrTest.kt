package com.example.perpustakaan2

import com.example.perpustakaan2.ui.paymentQrUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PaymentQrTest {
    @Test
    fun acceptsTheLiveApiQrisImageUrlAndExistingQrEndpoints() {
        val live = "https://app.apiqris.com/api/public/invoices/abe80c4e-430a-4671-9cab-31be0784a0d6/qr.png"
        val legacy = "https://app.apiqris.com/v1/qr/qr_123.png"
        val midtrans = "https://api.sandbox.midtrans.com/v2/qris/order/qr-code"
        assertEquals(live, paymentQrUrl(live))
        assertEquals(legacy, paymentQrUrl(legacy))
        assertEquals(midtrans, paymentQrUrl(midtrans))
        assertNull(paymentQrUrl(live.replace("apiqris.com", "apiqris.com.example.org")))
        assertNull(paymentQrUrl(live.replace("https://", "http://")))
        assertNull(paymentQrUrl(live.replace("/qr.png", "/other.png")))
    }
}

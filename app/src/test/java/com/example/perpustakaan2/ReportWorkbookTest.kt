package com.example.perpustakaan2

import com.example.perpustakaan2.ui.ReportSheet
import com.example.perpustakaan2.ui.writeReportWorkbook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class ReportWorkbookTest {
    @Test
    fun writesReportTabsWithNumericValuesAndSafeText() {
        val library = ReportSheet(
            "Perpustakaan",
            listOf(listOf("Periode (WIB)", "2024-02-01 sampai 2026-12-31")),
            listOf("Buku", "Jumlah"),
            listOf(listOf("=Judul <Buku> & 📚", 4L))
        )
        val plus = ReportSheet(
            "Langganan & Bayar",
            listOf(listOf("Pembayaran (Rp)", 90_000L)),
            listOf("Pesanan", "Total QRIS"),
            listOf(listOf("00123", 90_000L))
        )
        val buffer = ByteArrayOutputStream()
        writeReportWorkbook(buffer, listOf(library, plus))
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(buffer.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes()
            }
        }
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        fun parse(name: String) = builder.parse(ByteArrayInputStream(files.getValue(name)))
        val workbook = parse("xl/workbook.xml")
        val sheets = workbook.getElementsByTagName("sheet")
        assertEquals(2, sheets.length)
        assertEquals("Langganan & Bayar", sheets.item(1).attributes.getNamedItem("name").nodeValue)
        val librarySheet = parse("xl/worksheets/sheet1.xml")
        assertEquals("A3:B4", librarySheet.getElementsByTagName("autoFilter").item(0).attributes.getNamedItem("ref").nodeValue)
        val libraryXml = files.getValue("xl/worksheets/sheet1.xml").decodeToString()
        assertTrue(libraryXml.contains("t=\"inlineStr\"><is><t xml:space=\"preserve\">=Judul &lt;Buku&gt; &amp; 📚"))
        assertFalse(libraryXml.contains("<f>"))
        assertEquals("4", librarySheet.getElementsByTagName("v").item(0).textContent)
        val plusXml = files.getValue("xl/worksheets/sheet2.xml").decodeToString()
        assertTrue(plusXml.contains("<c r=\"A4\" t=\"inlineStr\"><is><t xml:space=\"preserve\">00123"))
        assertTrue(plusXml.contains("<c r=\"B4\"><v>90000</v></c>"))
    }
}

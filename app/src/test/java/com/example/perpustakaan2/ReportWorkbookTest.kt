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
    fun writesStyledReportTabsWithNumericValuesSafeTextAndValidOoxml() {
        val library = ReportSheet(
            name = "Perpustakaan",
            summary = listOf(listOf("Pinjaman reguler", 12L)),
            columns = listOf("Buku", "Aktivitas", "Jumlah"),
            rows = listOf(listOf("=Judul <Buku> & 📚", "Peminjaman", 4L)),
            subtitle = "Periode (WIB): 2026-02-01 s.d. 2026-12-31",
            detailTitle = "RINCIAN AKTIVITAS BUKU",
            statusColumns = setOf(1),
            centerColumns = setOf(1)
        )
        val plus = ReportSheet(
            name = "Langganan & Bayar",
            summary = listOf(
                listOf("Pembayaran terkonfirmasi (bruto) (Rp)", 90_000L),
                listOf("Biaya penyedia (Rp)", "Belum tersedia")
            ),
            columns = listOf("Pesanan", "Total QRIS", "Status"),
            rows = listOf(listOf("00123", 90_000L, "Lunas")),
            subtitle = "Periode (WIB): 2026-02-01 s.d. 2026-12-31   •   Mode: Live",
            detailTitle = "RINCIAN TRANSAKSI QRIS & LANGGANAN",
            currencyColumns = setOf(1),
            statusColumns = setOf(2),
            centerColumns = setOf(2)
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

        // Workbook & styles.xml must exist and parse cleanly
        val workbook = parse("xl/workbook.xml")
        val sheets = workbook.getElementsByTagName("sheet")
        assertEquals(2, sheets.length)
        assertEquals("Langganan & Bayar", sheets.item(1).attributes.getNamedItem("name").nodeValue)

        val styles = parse("xl/styles.xml")
        assertTrue(styles.getElementsByTagName("numFmt").length >= 2)
        assertTrue(styles.getElementsByTagName("cellXfs").length == 1)
        val relsXml = files.getValue("xl/_rels/workbook.xml.rels").decodeToString()
        assertTrue(relsXml.contains("Target=\"styles.xml\""))
        val contentTypesXml = files.getValue("[Content_Types].xml").decodeToString()
        assertTrue(contentTypesXml.contains("PartName=\"/xl/styles.xml\""))

        // Sheet 1: Perpustakaan
        val librarySheet = parse("xl/worksheets/sheet1.xml")
        // Rows: 1=Title, 2=Subtitle, 3=Spacer, 4=Section, 5=SummaryHeader, 6=Metric1, 7=Spacer, 8=DetailSection, 9=DetailHeader, 10=Row1
        assertEquals("A9:C10", librarySheet.getElementsByTagName("autoFilter").item(0).attributes.getNamedItem("ref").nodeValue)
        val libraryXml = files.getValue("xl/worksheets/sheet1.xml").decodeToString()
        // Strict ECMA-376 order: autoFilter BEFORE mergeCells BEFORE pageMargins BEFORE pageSetup
        assertTrue(libraryXml.indexOf("<autoFilter") < libraryXml.indexOf("<mergeCells"))
        assertTrue(libraryXml.indexOf("<mergeCells") < libraryXml.indexOf("<pageMargins"))
        assertTrue(libraryXml.indexOf("<pageMargins") < libraryXml.indexOf("<pageSetup"))
        // Formula injection protection & safe text
        assertTrue(libraryXml.contains("t=\"inlineStr\"><is><t xml:space=\"preserve\">=Judul &lt;Buku&gt; &amp; 📚"))
        assertFalse(libraryXml.contains("<f>"))
        // Numeric values remain raw numbers
        val libNumbers = librarySheet.getElementsByTagName("v")
        assertEquals("12", libNumbers.item(0).textContent)
        assertEquals("4", libNumbers.item(1).textContent)

        // Sheet 2: Langganan & Bayar
        val plusSheet = parse("xl/worksheets/sheet2.xml")
        // Rows: 1=Title, 2=Subtitle, 3=Spacer, 4=Section, 5=SummaryHeader, 6=Metric1, 7=Metric2, 8=Spacer, 9=DetailSection, 10=DetailHeader, 11=Row1
        assertEquals("A10:C11", plusSheet.getElementsByTagName("autoFilter").item(0).attributes.getNamedItem("ref").nodeValue)
        val plusXml = files.getValue("xl/worksheets/sheet2.xml").decodeToString()
        assertTrue(plusXml.contains("<c r=\"A11\" s=\"9\" t=\"inlineStr\"><is><t xml:space=\"preserve\">00123"))
        assertTrue(plusXml.contains("<c r=\"B11\" s=\"15\"><v>90000</v></c>"))
        // Status "Lunas" uses green success badge style (19)
        assertTrue(plusXml.contains("<c r=\"C11\" s=\"19\" t=\"inlineStr\"><is><t xml:space=\"preserve\">Lunas"))
    }

    @Test
    fun writesCleanEmptyStateRowWhenSheetHasNoRows() {
        val empty = ReportSheet(
            name = "Perpustakaan",
            summary = listOf(listOf("Pinjaman reguler", 0L)),
            columns = listOf("Buku", "Aktivitas", "Jumlah"),
            rows = emptyList(),
            subtitle = "Periode (WIB): 2026-12-01 s.d. 2026-12-10"
        )
        val buffer = ByteArrayOutputStream()
        writeReportWorkbook(buffer, listOf(empty))
        val files = mutableMapOf<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(buffer.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                files[entry.name] = zip.readBytes()
            }
        }
        val xml = files.getValue("xl/worksheets/sheet1.xml").decodeToString()
        assertTrue(xml.contains("Belum ada data tercatat pada periode ini."))
        val builder = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        builder.parse(ByteArrayInputStream(files.getValue("xl/worksheets/sheet1.xml")))
    }
}

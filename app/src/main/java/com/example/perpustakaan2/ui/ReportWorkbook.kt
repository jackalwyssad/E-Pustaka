// Pembuat file Excel (.xlsx) murni berbasis ZipOutputStream dan XML OOXML tanpa pustaka eksternal.
// Dipakai fitur ekspor laporan admin (AdminReportsActivity) untuk membungkus data ReportSheet ke format spreadsheet siap buka.
package com.example.perpustakaan2.ui

import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

internal data class ReportSheet(
    val name: String,
    val summary: List<List<Any?>>,
    val columns: List<String>,
    val rows: List<List<Any?>>,
    val title: String = "E-PUSTAKA  —  LAPORAN ${name.uppercase(Locale.ROOT)}",
    val subtitle: String = "",
    val detailTitle: String = "RINCIAN DATA",
    val currencyColumns: Set<Int> = emptySet(),
    val statusColumns: Set<Int> = emptySet(),
    val centerColumns: Set<Int> = emptySet()
)

private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
private const val LINKS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
private val excelEscape = Regex("_(?=x[0-9a-fA-F]{4}_)")

// Urutan indeks style yang harus sama persis dengan susunan <cellXfs> di xl/styles.xml
private const val STYLE_DEFAULT = 0
private const val STYLE_TITLE = 1
private const val STYLE_SUBTITLE = 2
private const val STYLE_SECTION = 3
private const val STYLE_SUMMARY_HEADER_LEFT = 4
private const val STYLE_SUMMARY_HEADER_RIGHT = 5
private const val STYLE_TABLE_HEADER_LEFT = 6
private const val STYLE_TABLE_HEADER_CENTER = 7
private const val STYLE_TABLE_HEADER_RIGHT = 8
private const val STYLE_TEXT_EVEN = 9
private const val STYLE_TEXT_ODD = 10
private const val STYLE_CENTER_EVEN = 11
private const val STYLE_CENTER_ODD = 12
private const val STYLE_NUM_EVEN = 13
private const val STYLE_NUM_ODD = 14
private const val STYLE_IDR_EVEN = 15
private const val STYLE_IDR_ODD = 16
private const val STYLE_MUTED_EVEN = 17
private const val STYLE_MUTED_ODD = 18
private const val STYLE_STATUS_SUCCESS = 19
private const val STYLE_STATUS_ERROR = 20
private const val STYLE_STATUS_WARN = 21
private const val STYLE_STATUS_NEUTRAL = 22
private const val STYLE_BADGE_PLUS = 23
private const val STYLE_BADGE_LOAN = 24
private const val STYLE_EMPTY_ROW = 25
private const val STYLE_FOOTER = 26

// Tulis seluruh paket arsip .xlsx (content types, relasi, workbook, style, dan tiap worksheet) ke OutputStream.
internal fun writeReportWorkbook(output: OutputStream, sheets: List<ReportSheet>) {
    require(sheets.isNotEmpty())
    ZipOutputStream(output).use { zip ->
        val xml = OutputStreamWriter(zip, Charsets.UTF_8)
        fun part(path: String, content: OutputStreamWriter.() -> Unit) {
            zip.putNextEntry(ZipEntry(path))
            xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
            xml.content()
            xml.flush()
            zip.closeEntry()
        }
        part("[Content_Types].xml") {
            append("<Types xmlns=\"$PACKAGE/content-types\">")
            append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
            append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>")
            append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"$XLSX_MIME.main+xml\"/>")
            append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>")
            sheets.indices.forEach { index ->
                append("<Override PartName=\"/xl/worksheets/sheet${index + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
            }
            append("</Types>")
        }
        part("_rels/.rels") {
            append("<Relationships xmlns=\"$PACKAGE/relationships\">")
            append("<Relationship Id=\"rId1\" Type=\"$LINKS/officeDocument\" Target=\"xl/workbook.xml\"/>")
            append("</Relationships>")
        }
        part("xl/workbook.xml") {
            append("<workbook xmlns=\"$MAIN\" xmlns:r=\"$LINKS\"><sheets>")
            sheets.forEachIndexed { index, sheet ->
                append("<sheet name=\"${sheet.name.xml()}\" sheetId=\"${index + 1}\" r:id=\"rId${index + 1}\"/>")
            }
            append("</sheets></workbook>")
        }
        part("xl/_rels/workbook.xml.rels") {
            append("<Relationships xmlns=\"$PACKAGE/relationships\">")
            sheets.indices.forEach { index ->
                val id = index + 1
                append("<Relationship Id=\"rId$id\" Type=\"$LINKS/worksheet\" Target=\"worksheets/sheet$id.xml\"/>")
            }
            append("<Relationship Id=\"rId${sheets.size + 1}\" Type=\"$LINKS/styles\" Target=\"styles.xml\"/>")
            append("</Relationships>")
        }
        part("xl/styles.xml") {
            writeStylesXml()
        }
        sheets.forEachIndexed { index, sheet ->
            part("xl/worksheets/sheet${index + 1}.xml") {
                writeWorksheet(sheet, isFirst = index == 0)
            }
        }
    }
}

// Bangun xl/styles.xml: format angka Rupiah/ribuan, palet font, warna fill, border, dan daftar 27 cellXfs.
private fun Appendable.writeStylesXml() {
    append("<styleSheet xmlns=\"$MAIN\">")
    // 1. Format angka kustom (164 = Rupiah, 165 = bilangan bulat dengan pemisah ribuan)
    append("<numFmts count=\"2\">")
    append("<numFmt numFmtId=\"164\" formatCode=\"&quot;Rp &quot;#,##0;-&quot;Rp &quot;#,##0;&quot;Rp &quot;0\"/>")
    append("<numFmt numFmtId=\"165\" formatCode=\"#,##0\"/>")
    append("</numFmts>")

    // 2. Daftar font (0..11) dengan palet warna maroon dan netral
    append("<fonts count=\"12\">")
    append("<font><sz val=\"10\"/><color rgb=\"FF2D1B1E\"/><name val=\"Calibri\"/></font>")                         // 0: Body
    append("<font><b/><sz val=\"14\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>")                      // 1: Banner Title
    append("<font><b/><i/><sz val=\"10\"/><color rgb=\"FF4A0E1A\"/><name val=\"Calibri\"/></font>")                  // 2: Subtitle
    append("<font><b/><sz val=\"10.5\"/><color rgb=\"FF701C2B\"/><name val=\"Calibri\"/></font>")                    // 3: Section & Maroon Badge
    append("<font><b/><sz val=\"10\"/><color rgb=\"FFFFFFFF\"/><name val=\"Calibri\"/></font>")                      // 4: Table Header
    append("<font><b/><sz val=\"10\"/><color rgb=\"FF701C2B\"/><name val=\"Calibri\"/></font>")                      // 5: Currency Highlight
    append("<font><b/><sz val=\"10\"/><color rgb=\"FF2D1B1E\"/><name val=\"Calibri\"/></font>")                      // 6: Bold Count
    append("<font><i/><sz val=\"9.5\"/><color rgb=\"FF8C7A7D\"/><name val=\"Calibri\"/></font>")                     // 7: Muted / Footer
    append("<font><b/><sz val=\"9.5\"/><color rgb=\"FF1B5E20\"/><name val=\"Calibri\"/></font>")                     // 8: Status Success
    append("<font><b/><sz val=\"9.5\"/><color rgb=\"FFB71C1C\"/><name val=\"Calibri\"/></font>")                     // 9: Status Error
    append("<font><b/><sz val=\"9.5\"/><color rgb=\"FF8A5A00\"/><name val=\"Calibri\"/></font>")                     // 10: Status Warn
    append("<font><b/><sz val=\"9.5\"/><color rgb=\"FF4E4245\"/><name val=\"Calibri\"/></font>")                     // 11: Status Neutral
    append("</fonts>")

    // 3. Daftar fill (indeks 0 none dan 1 gray125 wajib ada di Excel, 2..11 warna kustom)
    append("<fills count=\"12\">")
    append("<fill><patternFill patternType=\"none\"/></fill>")                                                       // 0
    append("<fill><patternFill patternType=\"gray125\"/></fill>")                                                    // 1
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF701C2B\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 2: Deep Maroon
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF4A0E1A\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 3: Dark Maroon
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFFDF8E2\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 4: Gold Cream
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFF7ECEE\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 5: Soft Rose
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFFAF6F1\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 6: Warm Zebra
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFFFFFFF\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 7: Pure White
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFE8F5E9\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 8: Soft Green
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFFFEBEE\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 9: Soft Red
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFFFF8E1\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 10: Soft Amber
    append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFF1ECE8\"/><bgColor indexed=\"64\"/></patternFill></fill>") // 11: Soft Gray
    append("</fills>")

    // 4. Daftar border (0..5) untuk grid tabel dan aksen garis bawah header
    append("<borders count=\"6\">")
    append("<border><left/><right/><top/><bottom/><diagonal/></border>") // 0: None
    append("<border>") // 1: Standard soft grid
    append("<left style=\"thin\"><color rgb=\"FFE5DCD3\"/></left>")
    append("<right style=\"thin\"><color rgb=\"FFE5DCD3\"/></right>")
    append("<top style=\"thin\"><color rgb=\"FFE5DCD3\"/></top>")
    append("<bottom style=\"thin\"><color rgb=\"FFE5DCD3\"/></bottom>")
    append("<diagonal/></border>")
    append("<border><left/><right/><top/><bottom style=\"medium\"><color rgb=\"FFD4AF37\"/></bottom><diagonal/></border>") // 2: Title Gold bottom
    append("<border><left/><right/><top/><bottom style=\"thin\"><color rgb=\"FFE6C665\"/></bottom><diagonal/></border>")   // 3: Subtitle Gold bottom
    append("<border>") // 4: Section maroon bottom
    append("<left style=\"thin\"><color rgb=\"FFE5DCD3\"/></left>")
    append("<right style=\"thin\"><color rgb=\"FFE5DCD3\"/></right>")
    append("<top style=\"thin\"><color rgb=\"FFE5DCD3\"/></top>")
    append("<bottom style=\"thin\"><color rgb=\"FF701C2B\"/></bottom>")
    append("<diagonal/></border>")
    append("<border>") // 5: Detail header with gold bottom
    append("<left style=\"thin\"><color rgb=\"FF4A0E1A\"/></left>")
    append("<right style=\"thin\"><color rgb=\"FF4A0E1A\"/></right>")
    append("<top style=\"thin\"><color rgb=\"FF4A0E1A\"/></top>")
    append("<bottom style=\"medium\"><color rgb=\"FFD4AF37\"/></bottom>")
    append("<diagonal/></border>")
    append("</borders>")

    // 5. Style dasar bawaan
    append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")

    // 6. Kombinasi format sel (0..26) sesuai konstanta STYLE_* di atas
    append("<cellXfs count=\"27\">")
    appendXf(0, 0, 0, 0, align = "left")                                                     // 0: DEFAULT
    appendXf(0, 1, 2, 2, align = "left", indent = 1)                                         // 1: TITLE
    appendXf(0, 2, 4, 3, align = "left", indent = 1)                                         // 2: SUBTITLE
    appendXf(0, 3, 5, 4, align = "left", indent = 1)                                         // 3: SECTION
    appendXf(0, 4, 3, 1, align = "left", wrap = true)                                        // 4: SUMMARY_HEADER_LEFT
    appendXf(0, 4, 3, 1, align = "right", wrap = true)                                       // 5: SUMMARY_HEADER_RIGHT
    appendXf(0, 4, 2, 5, align = "left", wrap = true)                                        // 6: TABLE_HEADER_LEFT
    appendXf(0, 4, 2, 5, align = "center", wrap = true)                                      // 7: TABLE_HEADER_CENTER
    appendXf(0, 4, 2, 5, align = "right", wrap = true)                                       // 8: TABLE_HEADER_RIGHT
    appendXf(0, 0, 7, 1, align = "left", wrap = true)                                        // 9: TEXT_EVEN
    appendXf(0, 0, 6, 1, align = "left", wrap = true)                                        // 10: TEXT_ODD
    appendXf(0, 0, 7, 1, align = "center", wrap = true)                                      // 11: CENTER_EVEN
    appendXf(0, 0, 6, 1, align = "center", wrap = true)                                      // 12: CENTER_ODD
    appendXf(165, 6, 7, 1, align = "right")                                                  // 13: NUM_EVEN
    appendXf(165, 6, 6, 1, align = "right")                                                  // 14: NUM_ODD
    appendXf(164, 5, 7, 1, align = "right")                                                  // 15: IDR_EVEN
    appendXf(164, 5, 6, 1, align = "right")                                                  // 16: IDR_ODD
    appendXf(0, 7, 7, 1, align = "right")                                                    // 17: MUTED_EVEN
    appendXf(0, 7, 6, 1, align = "right")                                                    // 18: MUTED_ODD
    appendXf(0, 8, 8, 1, align = "center")                                                   // 19: STATUS_SUCCESS
    appendXf(0, 9, 9, 1, align = "center")                                                   // 20: STATUS_ERROR
    appendXf(0, 10, 10, 1, align = "center")                                                 // 21: STATUS_WARN
    appendXf(0, 11, 11, 1, align = "center")                                                 // 22: STATUS_NEUTRAL
    appendXf(0, 3, 4, 1, align = "center")                                                   // 23: BADGE_PLUS
    appendXf(0, 3, 5, 1, align = "center")                                                   // 24: BADGE_LOAN
    appendXf(0, 7, 7, 1, align = "center")                                                   // 25: EMPTY_ROW
    appendXf(0, 7, 11, 1, align = "left", indent = 1)                                        // 26: FOOTER
    append("</cellXfs>")

    // 7. Nama style bawaan Normal
    append("<cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles>")
    append("</styleSheet>")
}

private fun Appendable.appendXf(
    numFmtId: Int,
    fontId: Int,
    fillId: Int,
    borderId: Int,
    align: String,
    wrap: Boolean = false,
    indent: Int = 0
) {
    append("<xf numFmtId=\"$numFmtId\" fontId=\"$fontId\" fillId=\"$fillId\" borderId=\"$borderId\" xfId=\"0\"")
    if (numFmtId != 0) append(" applyNumberFormat=\"1\"")
    if (fontId != 0) append(" applyFont=\"1\"")
    if (fillId != 0) append(" applyFill=\"1\"")
    if (borderId != 0) append(" applyBorder=\"1\"")
    append(" applyAlignment=\"1\">")
    append("<alignment horizontal=\"$align\" vertical=\"center\"")
    if (wrap) append(" wrapText=\"1\"")
    if (indent > 0) append(" indent=\"$indent\"")
    append("/></xf>")
}

// Tulis satu lembar kerja lengkap: lebar kolom otomatis, banner judul, ringkasan KPI, tabel rincian, AutoFilter, dan mergeCells.
private fun Appendable.writeWorksheet(sheet: ReportSheet, isFirst: Boolean) {
    val colCount = maxOf(sheet.columns.size, 2)
    val lastCol = columnName(colCount - 1)
    val merges = mutableListOf<String>()

    // Saring baris header "Indikator"/"Nilai" jika pemanggil sudah menyertakannya agar tidak dobel
    val summaryItems = sheet.summary.filterNot { row ->
        row.getOrNull(0)?.toString().equals("Indikator", ignoreCase = true) &&
            row.getOrNull(1)?.toString().equals("Nilai", ignoreCase = true)
    }

    append("<worksheet xmlns=\"$MAIN\">")
    append("<sheetPr><pageSetUpPr fitToPage=\"1\"/></sheetPr>")
    append("<sheetViews><sheetView")
    if (isFirst) append(" tabSelected=\"1\"")
    append(" workbookViewId=\"0\"/></sheetViews>")
    append("<sheetFormatPr defaultRowHeight=\"21\"/>")

    // Hitung lebar kolom otomatis berdasarkan header, ringkasan, dan panjang isi termasuk format Rupiah
    append("<cols>")
    for (col in 0 until colCount) {
        val headerLen = sheet.columns.getOrNull(col)?.length ?: 0
        val summaryLen = if (col < 2) {
            summaryItems.maxOfOrNull { row ->
                val raw = row.getOrNull(col)
                if (col == 1 && raw is Number) {
                    val isIdr = row.getOrNull(0)?.toString()?.contains("(Rp)", ignoreCase = true) == true
                    formattedNumericLength(raw, isIdr)
                } else {
                    raw?.toString()?.length ?: 0
                }
            } ?: 0
        } else 0
        val dataLen = sheet.rows.maxOfOrNull { row ->
            val raw = row.getOrNull(col)
            if (raw is Number) {
                formattedNumericLength(raw, col in sheet.currencyColumns)
            } else {
                raw?.toString()?.length ?: 0
            }
        } ?: 0
        val minW = when {
            col == 0 -> 28
            col in sheet.currencyColumns -> 18
            col in sheet.statusColumns -> 18
            else -> 15
        }
        val width = maxOf(headerLen + 4, summaryLen + 4, dataLen + 4, minW).coerceAtMost(48)
        append("<col min=\"${col + 1}\" max=\"${col + 1}\" width=\"$width\" customWidth=\"1\"/>")
    }
    append("</cols>")

    append("<sheetData>")
    var rowNum = 1

    // Baris 1: banner judul maroon yang digabung selebar tabel
    writeMergedBannerRow(rowNum, colCount, sheet.title, STYLE_TITLE, height = 34.0)
    merges.add("A$rowNum:$lastCol$rowNum")
    rowNum++

    // Baris 2 (opsional): subjudul periode laporan
    if (sheet.subtitle.isNotBlank()) {
        writeMergedBannerRow(rowNum, colCount, sheet.subtitle, STYLE_SUBTITLE, height = 22.0)
        merges.add("A$rowNum:$lastCol$rowNum")
        rowNum++
    }

    // Baris kosong pemisah
    append("<row r=\"$rowNum\" ht=\"10\" customHeight=\"1\"/>")
    rowNum++

    // Bagian ringkasan indikator utama (KPI)
    if (summaryItems.isNotEmpty()) {
        val summarySpan = minOf(2, colCount)
        writeMergedBannerRow(rowNum, summarySpan, "RINGKASAN INDIKATOR", STYLE_SECTION, height = 23.0)
        if (summarySpan > 1) merges.add("A$rowNum:${columnName(summarySpan - 1)}$rowNum")
        rowNum++

        writeStyledRow(
            row = rowNum,
            cells = listOf("Indikator", "Nilai"),
            styles = listOf(STYLE_SUMMARY_HEADER_LEFT, STYLE_SUMMARY_HEADER_RIGHT),
            height = 24.0
        )
        rowNum++

        summaryItems.forEachIndexed { idx, item ->
            val odd = idx % 2 == 1
            val label = item.getOrNull(0)?.toString().orEmpty()
            val value = item.getOrNull(1)
            val isIdr = label.contains("(Rp)", ignoreCase = true)
            val labelStyle = if (odd) STYLE_TEXT_ODD else STYLE_TEXT_EVEN
            val valueStyle = when {
                value is Long || value is Int -> when {
                    isIdr -> if (odd) STYLE_IDR_ODD else STYLE_IDR_EVEN
                    else -> if (odd) STYLE_NUM_ODD else STYLE_NUM_EVEN
                }
                value?.toString().equals("Belum tersedia", ignoreCase = true) ->
                    if (odd) STYLE_MUTED_ODD else STYLE_MUTED_EVEN
                else -> if (odd) STYLE_TEXT_ODD else STYLE_TEXT_EVEN
            }
            writeStyledRow(
                row = rowNum,
                cells = listOf(label, value),
                styles = listOf(labelStyle, valueStyle),
                height = 21.0
            )
            rowNum++
        }

        // Baris pemisah sebelum tabel rincian
        append("<row r=\"$rowNum\" ht=\"14\" customHeight=\"1\"/>")
        rowNum++
    }

    // Judul bagian tabel rincian
    writeMergedBannerRow(rowNum, colCount, sheet.detailTitle, STYLE_SECTION, height = 23.0)
    merges.add("A$rowNum:$lastCol$rowNum")
    rowNum++

    // Baris header tabel rincian (dipakai sebagai batas atas AutoFilter)
    val detailHeaderRow = rowNum
    val headerStyles = sheet.columns.indices.map { col ->
        when {
            col in sheet.currencyColumns || isMostlyNumericColumn(sheet, col) -> STYLE_TABLE_HEADER_RIGHT
            col in sheet.centerColumns || col in sheet.statusColumns -> STYLE_TABLE_HEADER_CENTER
            else -> STYLE_TABLE_HEADER_LEFT
        }
    }
    writeStyledRow(rowNum, sheet.columns, headerStyles, height = 26.0)
    rowNum++

    // Isi baris data rincian dengan warna belang (zebra)
    if (sheet.rows.isEmpty()) {
        writeMergedBannerRow(rowNum, colCount, "Belum ada data tercatat pada periode ini.", STYLE_EMPTY_ROW, height = 26.0)
        merges.add("A$rowNum:$lastCol$rowNum")
        rowNum++
    } else {
        sheet.rows.forEachIndexed { idx, dataRow ->
            val odd = idx % 2 == 1
            val styles = sheet.columns.indices.map { col ->
                val value = dataRow.getOrNull(col)
                resolveDataCellStyle(value, col, odd, sheet)
            }
            val padded = List(sheet.columns.size) { col -> dataRow.getOrNull(col) }
            writeStyledRow(rowNum, padded, styles, height = 22.0)
            rowNum++
        }
    }

    val filterEndRow = detailHeaderRow + sheet.rows.size

    // Catatan kaki di luar area AutoFilter supaya tidak ikut berpindah saat data diurutkan
    append("<row r=\"$rowNum\" ht=\"10\" customHeight=\"1\"/>")
    rowNum++
    val footerText = "Total baris data: ${sheet.rows.size}   •   Dihasilkan otomatis oleh E-Pustaka"
    writeMergedBannerRow(rowNum, colCount, footerText, STYLE_FOOTER, height = 20.0)
    merges.add("A$rowNum:$lastCol$rowNum")

    append("</sheetData>")

    // Urutan elemen wajib sesuai skema ECMA-376: autoFilter, mergeCells, pageMargins, pageSetup
    if (sheet.columns.isNotEmpty()) {
        val filterLastCol = columnName(sheet.columns.lastIndex)
        append("<autoFilter ref=\"A$detailHeaderRow:$filterLastCol$filterEndRow\"/>")
    }
    if (merges.isNotEmpty()) {
        append("<mergeCells count=\"${merges.size}\">")
        merges.forEach { ref -> append("<mergeCell ref=\"$ref\"/>") }
        append("</mergeCells>")
    }
    append("<pageMargins left=\"0.45\" right=\"0.45\" top=\"0.55\" bottom=\"0.55\" header=\"0.3\" footer=\"0.3\"/>")
    val orientation = if (colCount >= 5) "landscape" else "portrait"
    append("<pageSetup orientation=\"$orientation\" fitToWidth=\"1\" fitToHeight=\"0\"/>")
    append("</worksheet>")
}

private fun isMostlyNumericColumn(sheet: ReportSheet, col: Int): Boolean {
    if (sheet.rows.isEmpty()) return false
    return sheet.rows.any { val v = it.getOrNull(col); v is Long || v is Int }
}

// Tentukan indeks style untuk tiap sel data berdasarkan tipe angka, kolom Rupiah, status, atau perataan.
private fun resolveDataCellStyle(value: Any?, col: Int, odd: Boolean, sheet: ReportSheet): Int {
    if (value is Long || value is Int) {
        return if (col in sheet.currencyColumns) {
            if (odd) STYLE_IDR_ODD else STYLE_IDR_EVEN
        } else {
            if (odd) STYLE_NUM_ODD else STYLE_NUM_EVEN
        }
    }
    val text = value?.toString()?.trim().orEmpty()
    if (col in sheet.statusColumns && text.isNotEmpty()) {
        return when {
            text.equals("Lunas", ignoreCase = true) -> STYLE_STATUS_SUCCESS
            text.equals("Gagal", ignoreCase = true) || text.equals("Kedaluwarsa", ignoreCase = true) -> STYLE_STATUS_ERROR
            text.contains("Menunggu", ignoreCase = true) ||
                text.contains("Menyiapkan", ignoreCase = true) ||
                text.contains("sinkron", ignoreCase = true) -> STYLE_STATUS_WARN
            text.contains("Refund", ignoreCase = true) || text.contains("dikembalikan", ignoreCase = true) -> STYLE_STATUS_NEUTRAL
            text.equals("Baca Plus", ignoreCase = true) -> STYLE_BADGE_PLUS
            text.equals("Peminjaman", ignoreCase = true) || text.equals("Sesi Kilat", ignoreCase = true) -> STYLE_BADGE_LOAN
            else -> if (odd) STYLE_CENTER_ODD else STYLE_CENTER_EVEN
        }
    }
    if (text.equals("Belum tersedia", ignoreCase = true)) {
        return if (odd) STYLE_MUTED_ODD else STYLE_MUTED_EVEN
    }
    if (col in sheet.centerColumns) {
        return if (odd) STYLE_CENTER_ODD else STYLE_CENTER_EVEN
    }
    return if (odd) STYLE_TEXT_ODD else STYLE_TEXT_EVEN
}

private fun formattedNumericLength(value: Number, isIdr: Boolean): Int {
    val digits = value.toString().length
    val separators = (digits - 1) / 3
    return digits + separators + if (isIdr) 4 else 1
}

private fun Appendable.writeMergedBannerRow(row: Int, spanCols: Int, text: String, style: Int, height: Double) {
    append("<row r=\"$row\" ht=\"$height\" customHeight=\"1\">")
    append("<c r=\"A$row\" s=\"$style\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${text.xml()}</t></is></c>")
    for (col in 1 until spanCols) {
        append("<c r=\"${columnName(col)}$row\" s=\"$style\"/>")
    }
    append("</row>")
}

private fun Appendable.writeStyledRow(row: Int, cells: List<Any?>, styles: List<Int>, height: Double) {
    append("<row r=\"$row\" ht=\"$height\" customHeight=\"1\">")
    cells.forEachIndexed { index, cell ->
        val ref = "${columnName(index)}$row"
        val style = styles.getOrElse(index) { STYLE_DEFAULT }
        when (cell) {
            null -> append("<c r=\"$ref\" s=\"$style\"/>")
            is Long, is Int -> append("<c r=\"$ref\" s=\"$style\"><v>$cell</v></c>")
            else -> append("<c r=\"$ref\" s=\"$style\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${cell.toString().xml()}</t></is></c>")
        }
    }
    append("</row>")
}

// Ubah indeks kolom berbasis 0 menjadi nama kolom Excel (0 -> A, 25 -> Z, 26 -> AA).
private fun columnName(index: Int): String = buildString {
    var column = index + 1
    while (column > 0) {
        column--
        append('A' + column % 26)
        column /= 26
    }
}.reversed()

// Escape karakter khusus XML dan pola _xHHHH_ milik Excel serta buang karakter kontrol tak valid.
private fun String.xml(): String = buildString {
    val text = excelEscape.replace(this@xml.take(32_767), "_x005F_")
    var offset = 0
    while (offset < text.length) {
        val codePoint = text.codePointAt(offset)
        when (codePoint) {
            '&'.code -> append("&amp;")
            '<'.code -> append("&lt;")
            '>'.code -> append("&gt;")
            '"'.code -> append("&quot;")
            13 -> append("&#13;")
            9, 10, in 32..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(codePoint)
        }
        offset += Character.charCount(codePoint)
    }
}

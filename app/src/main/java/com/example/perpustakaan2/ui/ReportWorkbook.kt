package com.example.perpustakaan2.ui

import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal const val XLSX_MIME = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

internal data class ReportSheet(
    val name: String,
    val summary: List<List<Any?>>,
    val columns: List<String>,
    val rows: List<List<Any?>>
)

private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
private const val LINKS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
private val excelEscape = Regex("_(?=x[0-9a-fA-F]{4}_)")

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
            append("<Types xmlns=\"$PACKAGE/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>")
            append("<Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"$XLSX_MIME.main+xml\"/>")
            sheets.indices.forEach { index ->
                append("<Override PartName=\"/xl/worksheets/sheet${index + 1}.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
            }
            append("</Types>")
        }
        part("_rels/.rels") {
            append("<Relationships xmlns=\"$PACKAGE/relationships\"><Relationship Id=\"rId1\" Type=\"$LINKS/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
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
            append("</Relationships>")
        }
        sheets.forEachIndexed { index, sheet ->
            part("xl/worksheets/sheet${index + 1}.xml") {
                val headerRow = sheet.summary.size + 2
                append("<worksheet xmlns=\"$MAIN\"><cols>")
                sheet.columns.indices.forEach { column ->
                    val width = (sequenceOf(sheet.columns[column].length) +
                        (sheet.summary.asSequence() + sheet.rows.asSequence()).map { it.getOrNull(column)?.toString()?.length ?: 0 })
                        .max().plus(2).coerceIn(12, 55)
                    append("<col min=\"${column + 1}\" max=\"${column + 1}\" width=\"$width\" customWidth=\"1\"/>")
                }
                append("</cols><sheetData>")
                sheet.summary.forEachIndexed { row, cells -> writeRow(row + 1, cells) }
                writeRow(headerRow, sheet.columns)
                sheet.rows.forEachIndexed { row, cells -> writeRow(headerRow + row + 1, cells) }
                val lastColumn = columnName(sheet.columns.lastIndex)
                append("</sheetData><autoFilter ref=\"A$headerRow:$lastColumn${headerRow + sheet.rows.size}\"/></worksheet>")
            }
        }
    }
}

private fun Appendable.writeRow(row: Int, cells: List<Any?>) {
    append("<row r=\"$row\">")
    cells.forEachIndexed { index, cell ->
        if (cell == null) return@forEachIndexed
        val ref = "${columnName(index)}$row"
        if (cell is Long || cell is Int) append("<c r=\"$ref\"><v>$cell</v></c>")
        else append("<c r=\"$ref\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${cell.toString().xml()}</t></is></c>")
    }
    append("</row>")
}

private fun columnName(index: Int): String = buildString {
    var column = index + 1
    while (column > 0) {
        column--
        append('A' + column % 26)
        column /= 26
    }
}.reversed()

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

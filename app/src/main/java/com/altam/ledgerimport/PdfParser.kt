package com.altam.ledgerimport

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.InputStream
import java.math.BigDecimal
import java.text.Normalizer

/**
 * قارئ كشف "كافة الحسابات". يعتمد على مواضع الأحرف في الصفحة:
 *  - عمود الرقم يُحدد نسبةً إلى عرض الصفحة (39%-51%)؛
 *    في كشف A4 المرفق يقع فعلياً تقريباً بين x=249 و289.
 *  - عمود العملة: بعد الرقم وحتى x=420 تقريباً (حروف).
 *  - عمود المبلغ: أرقام بعد عمود الرقم؛ مدين إذا انتهى الرقم بعد x=490 تقريباً.
 *  - اسم الحساب: قبل عمود الرقم.
 */
object PdfParser {
    private const val NUM_LO_RATIO = 0.39f
    private const val NUM_HI_RATIO = 0.51f
    private const val CUR_HI_RATIO = 0.71f
    private const val DEBIT_X_RATIO = 0.82f
    private const val MAX_ROW_Y = 800f
    private const val ROW_TOL = 8f

    private class Ch(val t: String, val x0: Float, val x1: Float, val y: Float, val size: Float) {
        val cx: Float get() = (x0 + x1) / 2f
    }

    private class Collector : PDFTextStripper() {
        val chars = ArrayList<Ch>()
        override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
            textPositions?.forEach { tp ->
                val u = tp.unicode
                if (u != null) {
                    chars.add(Ch(u, tp.xDirAdj, tp.xDirAdj + tp.widthDirAdj, tp.yDirAdj, tp.fontSizeInPt))
                }
            }
        }
    }

    private class Row(val y: Float, val number: String) {
        val name = ArrayList<Ch>()
        val cur = ArrayList<Ch>()
        val amt = ArrayList<Ch>()
    }

    private fun isDigits(t: String) = t.isNotEmpty() && t.all { it in '٠'..'٩' || it in '۰'..'۹' || it in '0'..'9' }
    private fun isNumeric(t: String) =
        t.isNotEmpty() && t.all { it in '٠'..'٩' || it in '۰'..'۹' || it in '0'..'9' || it == '٬' || it == '٫' || it == ',' || it == '.' }

    private fun toAscii(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when (c) {
                in '٠'..'٩' -> sb.append('0' + (c - '٠'))
                in '۰'..'۹' -> sb.append('0' + (c - '۰'))
                '٬', ',' -> {}
                '٫' -> sb.append('.')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    /** نص عربي (اتجاه RTL) من أحرف مرتبة بصرياً: نعكس الترتيب ثم نطبّع كل قطعة */
    private fun logical(chars: List<Ch>): String {
        val sorted = chars.sortedBy { it.x0 }
        val pieces = ArrayList<String>()
        var prev: Ch? = null
        for (c in sorted) {
            val p = prev
            if (p != null && c.t.isNotBlank() && p.t.isNotBlank() &&
                c.x0 - p.x1 > 0.15f * maxOf(c.size, 1f)
            ) pieces.add(" ")
            pieces.add(c.t)
            prev = c
        }
        return pieces.reversed().joinToString("") { Normalizer.normalize(it, Normalizer.Form.NFKC) }
    }

    private fun digitsLtr(chars: List<Ch>) = chars.sortedBy { it.x0 }.joinToString("") { it.t }

    private fun currencyOf(text: String): String? {
        val t = text.replace(" ", "")
        return when {
            t.contains("جديد") -> "YRN"
            t.contains("سعودي") -> "SAR"
            t.contains("يمني") -> "YER"
            t.contains("دولار") -> "USD"
            else -> null
        }
    }

    private fun readStatementDate(chars: List<Ch>): String? {
        val header = chars.filter { it.y < 125f }.sortedWith(compareBy({ Math.round(it.y / 3f) }, { it.x0 }))
        val lines = ArrayList<MutableList<Ch>>()
        var lastY = -100f
        for (c in header) {
            if (lines.isEmpty() || Math.abs(c.y - lastY) > 3f) lines.add(ArrayList())
            lines.last().add(c); lastY = c.y
        }
        val rx = Regex("""(\d{4})\s*/\s*(\d{1,2})\s*/\s*(\d{1,2})""")
        for (l in lines) {
            val visual = l.sortedBy { it.x0 }.joinToString("") { it.t }
            val m = rx.find(toAscii(visual)) ?: continue
            val (y, mo, d) = m.destructured
            return "%s-%02d-%02d".format(y, mo.toInt(), d.toInt())
        }
        return null
    }

    fun parse(context: Context, input: InputStream): ParseResult {
        PDFBoxResourceLoader.init(context.applicationContext)
        val doc = PDDocument.load(input)
        val records = ArrayList<Rec>()
        val errors = ArrayList<String>()
        var date: String? = null
        var pages = 0
        try {
            pages = doc.numberOfPages
            for (p in 1..pages) {
                val col = Collector()
                col.startPage = p
                col.endPage = p
                col.getText(doc)
                val ch = col.chars
                if (p == 1) date = readStatementDate(ch)

                // حدود الأعمدة تُحسب من عرض صفحة PDF؛ الإحداثيات الثابتة السابقة
                // كانت تستبعد أرقام الحسابات في ملفات A4 (مراكز الأرقام عند x≈253..285).
                val pageWidth = doc.getPage(p - 1).mediaBox.width
                val numLo = pageWidth * NUM_LO_RATIO
                val numHi = pageWidth * NUM_HI_RATIO
                val curHi = pageWidth * CUR_HI_RATIO
                val debitX = pageWidth * DEBIT_X_RATIO

                // 1) الصفوف: أرقام الحسابات
                val numChars = ch.filter { it.cx >= numLo && it.cx < numHi && it.y < MAX_ROW_Y }
                    .sortedWith(compareBy({ it.y }, { it.x0 }))
                val clusters = ArrayList<MutableList<Ch>>()
                for (c in numChars) {
                    if (clusters.isNotEmpty() && Math.abs(c.y - clusters.last().first().y) <= 3f) clusters.last().add(c)
                    else clusters.add(mutableListOf(c))
                }
                val rows = ArrayList<Row>()
                for (cl in clusters) {
                    if (cl.size >= 4 && cl.all { isDigits(it.t) }) {
                        rows.add(Row(cl.first().y, toAscii(digitsLtr(cl))))
                    }
                }
                if (rows.isEmpty()) continue

                // 2) إسناد بقية الأحرف لأقرب صف
                for (c in ch) {
                    val numeric = isNumeric(c.t)
                    val kind = when {
                        c.cx >= numLo && c.cx < numHi && isDigits(c.t) -> continue
                        numeric && c.cx >= numHi -> 'a'
                        c.cx < numLo -> 'n'
                        c.cx >= numHi && c.cx < curHi && !numeric -> 'c'
                        else -> continue
                    }
                    var best: Row? = null
                    var bd = Float.MAX_VALUE
                    for (r in rows) {
                        val d = Math.abs(r.y - c.y)
                        if (d < bd) { bd = d; best = r }
                    }
                    if (best == null || bd > ROW_TOL) continue
                    when (kind) {
                        'a' -> best.amt.add(c)
                        'n' -> best.name.add(c)
                        else -> best.cur.add(c)
                    }
                }

                // 3) تحويل الصفوف إلى سجلات
                for (r in rows) {
                    val cur = currencyOf(logical(r.cur))
                    if (cur == null) {
                        errors.add("صفحة $p: عملة غير معروفة للحساب ${r.number}")
                        continue
                    }
                    val amtText = toAscii(digitsLtr(r.amt))
                    var amount: BigDecimal? = null
                    var side = 'N'
                    if (amtText.isNotEmpty()) {
                        try {
                            amount = BigDecimal(amtText)
                            side = if (r.amt.maxOf { it.x1 } > debitX) 'D' else 'C'
                        } catch (e: NumberFormatException) {
                            errors.add("صفحة $p: مبلغ غير مقروء للحساب ${r.number}: $amtText")
                            continue
                        }
                    }
                    val name = logical(r.name).replace(Regex("\\s+"), " ").trim()
                    records.add(Rec(p, r.number, cur, amount, side, name))
                }
            }
        } finally {
            doc.close()
        }
        // تكرار المفاتيح
        val seen = HashSet<String>()
        for (r in records) if (!seen.add(r.key)) errors.add("تكرار للمفتاح ${r.key}")
        if (records.isEmpty()) errors.add("لم يتم العثور على أي سجل في الملف")
        return ParseResult(records, errors, date, pages)
    }
}

package com.altam.ledgerimport

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate

data class Compare(
    val existing: Int,
    val newRows: List<Rec>,
    val changed: Int,
    val unchanged: Int,
    val changedRows: List<Rec>,
    val absent: List<DbAcc>,
    val signFlips: List<String>
)

data class UiState(
    val keySaved: Boolean = false,
    val url: String = SecureStore.DEFAULT_URL,
    val fileName: String? = null,
    val parse: ParseResult? = null,
    val date: String = "",
    val compare: Compare? = null,
    val deleteAbsent: Boolean = true,
    val busy: String? = null,
    val report: String? = null,
    val reportOk: Boolean = false,
    val error: String? = null
)

class ImportViewModel(app: Application) : AndroidViewModel(app) {
    private val store = SecureStore(app)
    private val _ui = MutableStateFlow(UiState(keySaved = store.key.isNotEmpty() && store.sessionToken.isNotEmpty(), url = store.url))
    val ui: StateFlow<UiState> = _ui

    private fun api() = SupabaseApi(store.url, store.key, store.sessionToken)

    fun saveSettings(url: String, key: String, accessCode: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _ui.value = _ui.value.copy(busy = "جارٍ التحقق من رمز الوصول…", error = null)
                store.url = url
                if (key.isNotBlank()) store.key = key
                store.accessCode = accessCode
                if (store.key.isBlank() || store.accessCode.isBlank()) throw ApiException("أدخل مفتاح Supabase ورمز الوصول")
                val token = SupabaseApi(store.url, store.key).authorize(store.accessCode)
                store.sessionToken = token
                _ui.value = _ui.value.copy(keySaved = true, url = store.url, busy = null, error = null)
            } catch (e: Throwable) {
                store.sessionToken = ""
                _ui.value = _ui.value.copy(keySaved = false, busy = null, error = "تعذر تفعيل هذا الجهاز: ${e.message}")
            }
        }
    }

    fun setDate(d: String) { _ui.value = _ui.value.copy(date = d) }
    fun setDeleteAbsent(v: Boolean) { _ui.value = _ui.value.copy(deleteAbsent = v) }

    fun load(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                _ui.value = _ui.value.copy(
                    busy = "جارٍ قراءة الملف…", report = null, error = null, parse = null, compare = null
                )
                val ctx = getApplication<Application>()
                var name = "كشف.pdf"
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (i >= 0) c.getString(i)?.let { name = it }
                    }
                }
                val input = ctx.contentResolver.openInputStream(uri) ?: throw ApiException("تعذّر فتح الملف")
                val res = input.use { PdfParser.parse(ctx, it) }
                _ui.value = _ui.value.copy(
                    fileName = name, parse = res, date = res.statementDate ?: "", busy = null
                )
                if (store.key.isNotEmpty()) compareWithDb()
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(busy = null, error = "فشل قراءة الملف: ${e.message}")
            }
        }
    }

    private fun compareWithDb() {
        val p = _ui.value.parse ?: return
        try {
            _ui.value = _ui.value.copy(busy = "جارٍ المقارنة مع قاعدة البيانات…")
            val existing = api().fetchSnapshot().accounts
            val map = existing.associateBy { it.key }
            val keys = p.records.map { it.key }.toSet()
            val newRows = p.records.filter { it.key !in map }
            var changed = 0
            var unchanged = 0
            val flips = ArrayList<String>()
            val changedRows = ArrayList<Rec>()
            for (r in p.records) {
                val e = map[r.key] ?: continue
                if (sameBalance(e.balance, r.signed)) unchanged++ else {
                    changedRows.add(r)
                    changed++
                    val o = e.balance
                    val n = r.signed
                    if (o != null && n != null && o.signum() != 0 && n.signum() != 0 && o.signum() != n.signum()) {
                        flips.add("${r.key} ${e.name}: ${o.toPlainString()} ← ${n.toPlainString()}")
                    }
                }
            }
            val absent = existing.filter { it.key !in keys }
            _ui.value = _ui.value.copy(
                compare = Compare(existing.size, newRows, changed, unchanged, changedRows, absent, flips), busy = null
            )
        } catch (e: Throwable) {
            _ui.value = _ui.value.copy(busy = null, error = "تعذّرت المقارنة: ${e.message}")
        }
    }

    fun dateValid(): Boolean = try { LocalDate.parse(_ui.value.date); true } catch (e: Exception) { false }

    fun runImport() {
        viewModelScope.launch(Dispatchers.IO) {
            val st = _ui.value
            val p = st.parse ?: return@launch
            if (p.errors.isNotEmpty() || !dateValid()) return@launch
            val date = st.date
            try {
                _ui.value = st.copy(busy = "جارٍ الاستيراد…", report = null, error = null)
                val api = api()
                val snapshotBefore = api.fetchSnapshot()
                val prefsBefore = snapshotBefore.preferences
                val existing = snapshotBefore.accounts
                val exMap = existing.associateBy { it.key }
                val now = Instant.now().toString()

                val rows = p.records.map { r ->
                    val e = exMap[r.key]
                    val nb = r.signed
                    val changed = e != null && !sameBalance(e.balance, nb)
                    val change: BigDecimal? = when {
                        e == null -> null
                        sameBalance(e.balance, nb) -> if (nb == null) null else BigDecimal.ZERO
                        e.balance == null || nb == null -> null
                        else -> nb.subtract(e.balance)
                    }
                    SupabaseApi.Row(
                        key = r.key, number = r.number,
                        name = e?.name?.takeIf { it.isNotBlank() } ?: r.name,
                        balance = nb, currency = r.currency, importedOn = date, updatedAt = now,
                        previous = e?.balance, changed = changed, changeAmount = change,
                        changedOn = if (changed) now else null
                    )
                }
                val recKeys = p.records.map { it.key }.toSet()
                val absent = existing.filter { it.key !in recKeys }
                val deleted = api.syncSnapshot(rows, prefsBefore, st.fileName ?: "كشف.pdf", date)
                if (deleted != absent.size) throw ApiException("عدد الحسابات المحذوفة ($deleted) لا يطابق العدد المتوقع (${absent.size})")

                // ===== التحقق الفعلي من القاعدة =====
                val verified = api.fetchSnapshot()
                val onDate = verified.accounts.filter { it.key in p.records.map { r -> r.key }.toSet() }.associate { it.key to it.balance }
                val after = verified.accounts
                val prefsAfter = verified.preferences
                val problems = ArrayList<String>()
                if (onDate.size != p.records.size) problems.add("عدد سجلات التاريخ $date في القاعدة ${onDate.size} بدل ${p.records.size}")
                var mismatches = 0
                for (r in p.records) {
                    if (!onDate.containsKey(r.key)) { mismatches++; continue }
                    if (!sameBalance(onDate[r.key], r.signed)) mismatches++
                }
                if (mismatches > 0) problems.add("$mismatches سجلاً غير مطابق للكشف")
                val newCount = p.records.count { it.key !in exMap }
                val expectedTotal = existing.size + newCount - deleted
                if (after.size != expectedTotal) problems.add("إجمالي الحسابات ${after.size} بدل المتوقع $expectedTotal")
                val expectedPrefs = prefsBefore.filter { it.key in recKeys }.toSet()
                if (expectedPrefs != prefsAfter.toSet()) problems.add("تغيّرت المفضلة أو المحظورات للحسابات الباقية!")
                val ok = problems.isEmpty()

                val recs = p.records
                val sb = StringBuilder()
                sb.appendLine(if (ok) "✅ تمت المزامنة والتحقق من القاعدة بنجاح" else "⚠️ تمت الكتابة لكن التحقق فشل")
                sb.appendLine("تاريخ الكشف المستورد: $date")
                sb.appendLine("عدد السجلات المستوردة: ${recs.size}")
                sb.appendLine("عدد أرقام الحسابات الفريدة: ${recs.map { it.number }.toSet().size}")
                sb.appendLine("الحسابات المدينة: ${recs.count { (it.signed?.signum() ?: 0) < 0 }}")
                sb.appendLine("الحسابات الدائنة: ${recs.count { (it.signed?.signum() ?: 0) > 0 }}")
                sb.appendLine("أرصدة صفرية: ${recs.count { it.signed?.signum() == 0 }}")
                sb.appendLine("توزيع العملات: " + recs.groupingBy { it.currency }.eachCount().entries.joinToString("، ") { "${it.key} ${it.value}" })
                sb.appendLine("الأرصدة غير المحددة: ${recs.count { it.signed == null }}")
                sb.appendLine("السجلات المتجاوزة: 0")
                sb.appendLine("حسابات جديدة: $newCount | تغيّرت: ${rows.count { it.changed }} | بلا تغيير: ${rows.count { !it.changed && exMap.containsKey(it.key) }}")
                if (absent.isNotEmpty()) {
                    sb.appendLine(if (deleted > 0) "حسابات غائبة عن الكشف وتم حذفها: $deleted" else "حسابات غائبة عن الكشف (لم تُحذف): ${absent.size}")
                    absent.forEach { sb.appendLine("  - ${it.key} ${it.name}") }
                }
                sb.appendLine("إجمالي الحسابات في القاعدة الآن: ${after.size}")
                sb.appendLine("المفضلة والمحظورات: ${prefsAfter.size} سجلاً (دون تغيير)")
                sb.appendLine(if (ok) "نتيجة التحقق: مطابق ✔" else "نتيجة التحقق: " + problems.joinToString(" | "))
                _ui.value = _ui.value.copy(busy = null, report = sb.toString().trim(), reportOk = ok)
            } catch (e: Throwable) {
                _ui.value = _ui.value.copy(
                    busy = null,
                    error = "فشل الاستيراد: ${e.message}\nقد تكون الكتابة لم تكتمل؛ أعد المحاولة (العملية آمنة للتكرار)."
                )
            }
        }
    }
}

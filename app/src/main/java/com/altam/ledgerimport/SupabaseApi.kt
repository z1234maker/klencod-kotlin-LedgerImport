package com.altam.ledgerimport

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class ApiException(message: String) : Exception(message)

/** عميل REST بسيط لـ Supabase (PostgREST). */
class SupabaseApi(baseUrl: String, private val key: String) {
    private val base = baseUrl.trim().trimEnd('/')

    private fun call(path: String, method: String, prefer: String? = null, body: String? = null): String {
        val conn = URL(base + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20000
            conn.readTimeout = 90000
            conn.setRequestProperty("apikey", key)
            if (key.startsWith("eyJ")) conn.setRequestProperty("Authorization", "Bearer $key")
            conn.setRequestProperty("Accept", "application/json")
            if (prefer != null) conn.setRequestProperty("Prefer", prefer)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiException("خطأ $code من الخادم: ${text.take(300)}")
            return text
        } finally {
            conn.disconnect()
        }
    }

    private fun getAll(table: String, query: String): JSONArray {
        val all = JSONArray()
        var offset = 0
        while (true) {
            val txt = call("/rest/v1/$table?$query&limit=1000&offset=$offset", "GET")
            val arr = JSONArray(txt)
            for (i in 0 until arr.length()) all.put(arr.get(i))
            if (arr.length() < 1000) break
            offset += 1000
        }
        return all
    }

    private fun JSONObject.bal(name: String): BigDecimal? =
        if (isNull(name)) null else BigDecimal(getString(name))

    fun fetchAccounts(): List<DbAcc> {
        val arr = getAll("ledger_shared_accounts", "select=account_key,customer_name,balance::text&order=account_key")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            DbAcc(o.getString("account_key"), o.optString("customer_name", ""), o.bal("balance"))
        }
    }

    fun fetchBalancesOn(date: String): Map<String, BigDecimal?> {
        val arr = getAll("ledger_shared_accounts", "select=account_key,balance::text&imported_on=eq.$date&order=account_key")
        val m = HashMap<String, BigDecimal?>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            m[o.getString("account_key")] = o.bal("balance")
        }
        return m
    }

    fun fetchPrefs(): List<DbPref> {
        val arr = getAll("ledger_shared_preferences", "select=account_key,is_favorite,is_blocked&order=account_key")
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            DbPref(o.getString("account_key"), o.getBoolean("is_favorite"), o.getBoolean("is_blocked"))
        }
    }

    private fun num(v: BigDecimal?) = v?.toPlainString() ?: "null"
    private fun str(v: String?) = if (v == null) "null" else JSONObject.quote(v)

    class Row(
        val key: String, val number: String, val name: String, val balance: BigDecimal?,
        val currency: String, val importedOn: String, val updatedAt: String,
        val previous: BigDecimal?, val changed: Boolean, val changeAmount: BigDecimal?, val changedOn: String?
    )

    /** رفع دفعة واحدة (طلب واحد = عملية ذرية واحدة في القاعدة). */
    fun upsertAccounts(rows: List<Row>) {
        val sb = StringBuilder("[")
        rows.forEachIndexed { i, r ->
            if (i > 0) sb.append(',')
            sb.append("{\"account_key\":").append(str(r.key))
                .append(",\"account_number\":").append(str(r.number))
                .append(",\"customer_name\":").append(str(r.name))
                .append(",\"balance\":").append(num(r.balance))
                .append(",\"currency\":").append(str(r.currency))
                .append(",\"imported_on\":").append(str(r.importedOn))
                .append(",\"updated_at\":").append(str(r.updatedAt))
                .append(",\"previous_balance\":").append(num(r.previous))
                .append(",\"changed_since_previous\":").append(r.changed)
                .append(",\"change_amount\":").append(num(r.changeAmount))
                .append(",\"changed_on\":").append(str(r.changedOn))
                .append('}')
        }
        sb.append(']')
        call(
            "/rest/v1/ledger_shared_accounts?on_conflict=account_key", "POST",
            prefer = "resolution=merge-duplicates,return=minimal", body = sb.toString()
        )
    }

    fun insertBatch(sourceFile: String, importedOn: String, total: Int, missing: Int) {
        val body = "{\"source_file\":${str(sourceFile)},\"imported_on\":${str(importedOn)}," +
            "\"total_accounts\":$total,\"missing_balances\":$missing}"
        call("/rest/v1/ledger_import_batches", "POST", prefer = "return=minimal", body = body)
    }

    /** حذف حسابات محددة فقط، وبشرط أن يكون تاريخ استيرادها أقدم من تاريخ الكشف. */
    fun deleteAccounts(keys: List<String>, beforeDate: String) {
        if (keys.isEmpty()) return
        val list = "in.(" + keys.joinToString(",") { "\"$it\"" } + ")"
        call(
            "/rest/v1/ledger_shared_accounts?imported_on=lt.$beforeDate&account_key=" + URLEncoder.encode(list, "UTF-8"),
            "DELETE", prefer = "return=minimal"
        )
    }
}

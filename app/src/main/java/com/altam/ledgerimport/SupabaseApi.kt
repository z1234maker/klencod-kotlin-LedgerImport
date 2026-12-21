package com.altam.ledgerimport

import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URL

class ApiException(message: String) : Exception(message)

class SupabaseApi(
    baseUrl: String,
    private val key: String,
    private val sessionToken: String = ""
) {
    private val endpoint = baseUrl.trim().trimEnd('/') + "/functions/v1/ledger-sync"

    private fun call(method: String, body: JSONObject? = null, authorize: Boolean = false): JSONObject {
        val conn = URL(endpoint).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 20000
            conn.readTimeout = 90000
            conn.setRequestProperty("apikey", key)
            if (key.startsWith("eyJ")) conn.setRequestProperty("Authorization", "Bearer $key")
            if (!authorize && sessionToken.isNotBlank()) conn.setRequestProperty("x-ledger-session", sessionToken)
            conn.setRequestProperty("Accept", "application/json")
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val raw = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "{}"
            val json = try { JSONObject(raw) } catch (_: Exception) { JSONObject().put("error", raw) }
            if (code !in 200..299) throw ApiException("خطأ $code من الخادم: ${json.optString("error", raw).take(400)}")
            return json
        } finally { conn.disconnect() }
    }

    fun authorize(accessCode: String): String {
        val result = call("POST", JSONObject().put("action", "authorize").put("access_code", accessCode), true)
        return result.optString("session_token").takeIf { it.isNotBlank() }
            ?: throw ApiException("لم يُرجع الخادم رمز جلسة صالحاً")
    }

    data class Snapshot(val accounts: List<DbAcc>, val preferences: List<DbPref>)

    fun fetchSnapshot(): Snapshot {
        val result = call("GET")
        val a = result.optJSONArray("accounts") ?: JSONArray()
        val p = result.optJSONArray("preferences") ?: JSONArray()
        val accounts = (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            DbAcc(o.getString("account_key"), o.optString("customer_name", ""),
                if (o.isNull("balance")) null else BigDecimal(o.getString("balance")))
        }
        val prefs = (0 until p.length()).map { i ->
            val o = p.getJSONObject(i)
            DbPref(o.getString("account_key"), o.optBoolean("is_favorite"), o.optBoolean("is_blocked"))
        }
        return Snapshot(accounts, prefs)
    }

    class Row(
        val key: String, val number: String, val name: String, val balance: BigDecimal?,
        val currency: String, val importedOn: String, val updatedAt: String,
        val previous: BigDecimal?, val changed: Boolean, val changeAmount: BigDecimal?, val changedOn: String?
    )

    fun syncSnapshot(rows: List<Row>, preferences: List<DbPref>, sourceFile: String, date: String): Int {
        val accounts = JSONArray()
        rows.forEach { r ->
            accounts.put(JSONObject()
                .put("account_key", r.key).put("account_number", r.number).put("customer_name", r.name)
                .put("balance", r.balance?.toPlainString() ?: JSONObject.NULL).put("currency", r.currency))
        }
        val prefs = JSONArray()
        preferences.forEach { p ->
            prefs.put(JSONObject().put("account_key", p.key).put("is_favorite", p.fav).put("is_blocked", p.blocked))
        }
        val body = JSONObject().put("accounts", accounts).put("preferences", prefs)
            .put("source_file", sourceFile).put("imported_on", date)
        val result = call("POST", body)
        return result.optInt("deleted_count", -1).also {
            if (it < 0) throw ApiException("الخادم لم يؤكد عدد الحسابات المحذوفة")
        }
    }
}

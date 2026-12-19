package com.altam.ledgerimport

import java.math.BigDecimal

/** سجل واحد من الكشف: side = 'D' مدين، 'C' دائن، 'N' بلا رصيد (غير محدد) */
data class Rec(
    val page: Int,
    val number: String,
    val currency: String,
    val amount: BigDecimal?,
    val side: Char,
    val name: String
) {
    val key: String get() = "$number:$currency"

    /** القيمة المخزنة في القاعدة: المدين سالب، الدائن موجب، غير المحدد null */
    val signed: BigDecimal?
        get() = when {
            amount == null -> null
            side == 'D' -> amount.negate()
            else -> amount
        }
}

data class ParseResult(
    val records: List<Rec>,
    val errors: List<String>,
    val statementDate: String?,
    val pages: Int
)

data class DbAcc(val key: String, val name: String, val balance: BigDecimal?)

data class DbPref(val key: String, val fav: Boolean, val blocked: Boolean)

fun sameBalance(a: BigDecimal?, b: BigDecimal?): Boolean =
    (a == null && b == null) || (a != null && b != null && a.compareTo(b) == 0)

@file:Suppress("SpellCheckingInspection")

package taboolib.common5

// 兼容旧版整数参数，4 是 BigDecimal 和 RoundingMode.valueOf(int) 约定的四舍五入模式。
private const val LEGACY_HALF_UP = 4

inline val Any?.cint: Int
    get() = Coerce.toInteger(this)

inline val Any?.cdouble: Double
    get() = Coerce.toDouble(this)

inline val Any?.cfloat: Float
    get() = Coerce.toFloat(this)

inline val Any?.clong: Long
    get() = Coerce.toLong(this)

inline val Any?.cshort: Short
    get() = Coerce.toShort(this)

inline val Any?.cbyte: Byte
    get() = Coerce.toByte(this)

inline val Any?.cchar: Char
    get() = Coerce.toChar(this)

inline val Any?.cbool: Boolean
    get() = Coerce.toBoolean(this)

inline val Any?.cByteArray: ByteArray
    get() = Coerce.toByteArray(this)

fun Double.format(digits: Int = 2, roundingMode: Int = LEGACY_HALF_UP): Double {
    return try {
        Coerce.format(this, digits, roundingMode)
    } catch (_: Throwable) {
        0.0
    }
}

fun Float.format(digits: Int = 2, roundingMode: Int = LEGACY_HALF_UP): Float {
    return try {
        Coerce.format(this, digits, roundingMode)
    } catch (_: Throwable) {
        0f
    }
}

infix fun String.eqic(other: String): Boolean {
    return this.equals(other, ignoreCase = true)
}
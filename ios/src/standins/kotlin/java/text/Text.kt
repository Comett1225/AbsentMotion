@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package java.text

import java.util.Locale
import platform.Foundation.NSCaseInsensitiveSearch
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDiacriticInsensitiveSearch
import platform.Foundation.NSLocale
import platform.Foundation.NSMakeRange
import platform.Foundation.NSNumber
import platform.Foundation.NSNumberFormatter
import platform.Foundation.NSNumberFormatterDecimalStyle
import platform.Foundation.NSString
import platform.Foundation.NSStringEnumerationByComposedCharacterSequences
import platform.Foundation.NSStringEnumerationBySentences
import platform.Foundation.NSStringEnumerationByWords
import platform.Foundation.NSWidthInsensitiveSearch
import platform.Foundation.compare
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.decomposedStringWithCanonicalMapping
import platform.Foundation.decomposedStringWithCompatibilityMapping
import platform.Foundation.enumerateSubstringsInRange
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.Foundation.precomposedStringWithCompatibilityMapping
import kotlinx.cinterop.useContents

private fun nsLocale(locale: Locale): NSLocale = NSLocale(localeIdentifier = locale.toLanguageTag().replace('-', '_'))

open class ParseException(message: String?, val errorOffset: Int) : Exception(message)

open class Collator private constructor(private val locale: Locale) : Comparator<Any?> {
    var strength: Int = TERTIARY

    @Suppress("CAST_NEVER_SUCCEEDS")
    override fun compare(a: Any?, b: Any?): Int {
        val x = a.toString()
        val y = b.toString()
        val options = when (strength) {
            PRIMARY -> NSCaseInsensitiveSearch or NSDiacriticInsensitiveSearch or NSWidthInsensitiveSearch
            SECONDARY -> NSCaseInsensitiveSearch or NSWidthInsensitiveSearch
            else -> 0uL
        }
        return (x as NSString).compare(y, options, NSMakeRange(0u, x.length.toULong()), nsLocale(locale)).toInt()
    }

    companion object {
        const val PRIMARY = 0
        const val SECONDARY = 1
        const val TERTIARY = 2
        const val IDENTICAL = 3
        fun getInstance(): Collator = Collator(Locale.getDefault())
        fun getInstance(locale: Locale): Collator = Collator(locale)
    }
}

open class NumberFormat private constructor(private val locale: Locale, private val integer: Boolean) {
    var maximumFractionDigits: Int = if (integer) 0 else 3
    var minimumFractionDigits: Int = 0
    var isGroupingUsed: Boolean = true

    private fun formatter(): NSNumberFormatter = NSNumberFormatter().also { f ->
        f.locale = nsLocale(locale)
        f.numberStyle = NSNumberFormatterDecimalStyle
        f.maximumFractionDigits = maximumFractionDigits.toULong()
        f.minimumFractionDigits = minimumFractionDigits.toULong()
        f.usesGroupingSeparator = isGroupingUsed
    }

    fun format(value: Number): String = when (value) {
        is Long, is Int, is Short, is Byte -> format(value.toLong())
        else -> format(value.toDouble())
    }
    fun format(value: Long): String = formatter().stringFromNumber(NSNumber(longLong = value)) ?: value.toString()
    fun format(value: Double): String = formatter().stringFromNumber(NSNumber(double = value)) ?: value.toString()

    companion object {
        fun getIntegerInstance(): NumberFormat = NumberFormat(Locale.getDefault(), true)
        fun getIntegerInstance(locale: Locale): NumberFormat = NumberFormat(locale, true)
        fun getNumberInstance(): NumberFormat = NumberFormat(Locale.getDefault(), false)
        fun getNumberInstance(locale: Locale): NumberFormat = NumberFormat(locale, false)
        fun getInstance(): NumberFormat = getNumberInstance()
        fun getInstance(locale: Locale): NumberFormat = getNumberInstance(locale)
    }
}

open class SimpleDateFormat(private val pattern: String, private val locale: Locale = Locale.getDefault()) {
    fun format(date: java.util.Date): String {
        val f = NSDateFormatter()
        f.dateFormat = pattern
        f.setLocale(nsLocale(locale))
        return f.stringFromDate(NSDate.dateWithTimeIntervalSince1970(date.time / 1000.0))
    }
}

object Normalizer {
    enum class Form { NFD, NFC, NFKD, NFKC }

    @Suppress("CAST_NEVER_SUCCEEDS")
    fun normalize(text: CharSequence, form: Form): String {
        val s = text.toString() as NSString
        return when (form) {
            Form.NFD -> s.decomposedStringWithCanonicalMapping
            Form.NFC -> s.precomposedStringWithCanonicalMapping
            Form.NFKD -> s.decomposedStringWithCompatibilityMapping
            Form.NFKC -> s.precomposedStringWithCompatibilityMapping
        }
    }

    fun isNormalized(text: CharSequence, form: Form): Boolean = normalize(text, form) == text.toString()
}

class BreakIterator private constructor(private val unit: ULong) {
    private var bounds = intArrayOf(0)
    private var index = 0

    @Suppress("CAST_NEVER_SUCCEEDS")
    fun setText(text: String) {
        val marks = mutableSetOf(0, text.length)
        (text as NSString).enumerateSubstringsInRange(NSMakeRange(0u, text.length.toULong()), unit) { _, range, _, _ ->
            range.useContents {
                marks += location.toInt()
                marks += (location + length).toInt()
            }
        }
        bounds = marks.sorted().toIntArray()
        index = 0
    }

    fun first(): Int {
        index = 0
        return bounds[0]
    }

    fun next(): Int {
        if (index + 1 >= bounds.size) return DONE
        index++
        return bounds[index]
    }

    fun last(): Int {
        index = bounds.size - 1
        return bounds[index]
    }

    fun current(): Int = bounds[index]

    companion object {
        const val DONE = -1
        fun getWordInstance(): BreakIterator = BreakIterator(NSStringEnumerationByWords)
        fun getWordInstance(locale: Locale): BreakIterator = getWordInstance()
        fun getCharacterInstance(): BreakIterator = BreakIterator(NSStringEnumerationByComposedCharacterSequences)
        fun getCharacterInstance(locale: Locale): BreakIterator = getCharacterInstance()
        fun getSentenceInstance(): BreakIterator = BreakIterator(NSStringEnumerationBySentences)
    }
}

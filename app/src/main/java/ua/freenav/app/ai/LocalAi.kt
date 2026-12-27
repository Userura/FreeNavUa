package ua.freenav.app.ai

import java.util.Locale

/**
 * On-device assistant ("locally trained" rules and fuzzy matching).
 *
 * It understands natural Ukrainian requests ("знайди аптеку поруч", "як доїхати
 * до Києва", "вул. Шевченка 10 Львів"), expands common abbreviations,
 * transliterates Latin input, fixes typos and recognizes place categories.
 * Everything runs on the phone: no internet, no keys and no paid APIs.
 */
object LocalAi {

    enum class Intent { SEARCH, NEARBY, NAVIGATE }

    data class Analysis(
        val intent: Intent,
        val cleaned: String,
        val category: Int?,
        val nearMe: Boolean,
        val note: String
    )

    /** Category labels, the same order as OfflineSearch.POI_CATEGORIES. */
    private val CATEGORY_NAMES = listOf(
        "магазин", "аптека", "АЗС", "лікарня", "кафе", "банк", "пошта", "парковка",
        "готель", "транспорт", "автосервіс", "освіта", "спорт", "культура", "ринок"
    )

    private val NEAR_WORDS = setOf(
        "біля", "поруч", "поблизу", "недалеко", "рядом", "ближче", "поряд",
        "найближчий", "найближча", "найближче", "найближчі", "найближчу", "найближчого"
    )
    private val NAV_WORDS = setOf(
        "їхати", "поїхати", "доїхати", "дістатися", "дістатись", "добратися", "добратись",
        "маршрут", "маршруту", "маршрутом", "проїзд", "навігація", "проклади", "прокласти",
        "вести", "навігувати"
    )
    private val FILLER_WORDS = setOf(
        "знайди", "знайти", "пошукай", "пошукати", "покажи", "показати", "мені", "будь", "ласка",
        "де", "знаходиться", "розташований", "розташована", "розташоване", "адреса", "адресу",
        "пошук", "потрібен", "потрібна", "потрібно", "хочу", "я", "мене", "є", "що", "це",
        "до", "в", "у", "на", "з", "і", "та"
    )

    /** Words people use for a place category. */
    private val CATEGORY_SYNONYMS: Map<String, Int> = buildMap {
        fun add(cat: Int, vararg words: String) {
            for (w in words) put(w, cat)
        }
        add(
            0, "магазин", "магазину", "магазини", "супермаркет", "продукти", "продуктів", "купити"
        )
        add(
            1, "аптека", "аптеку", "аптеки", "аптеці", "аптек", "аптекою",
            "ліки", "ліків", "лікарства", "лікарство", "медикаменти", "фармація"
        )
        add(
            2, "азс", "заправка", "заправку", "заправки", "заправитись", "заправитися",
            "бензин", "бензину", "пальне", "пального", "паливо", "палива", "дп"
        )
        add(
            3, "лікарня", "лікарню", "лікарні", "лікар", "лікаря", "клініка", "клініку",
            "поліклініка", "поліклініку", "швидка", "медзаклад"
        )
        add(
            4, "кафе", "ресторан", "ресторану", "поїсти", "їжа", "їжу", "їсти",
            "перекусити", "перекус", "кава", "каву", "кавярня", "кавярню", "піцерія",
            "піцерію", "бар", "їдальня"
        )
        add(
            5, "банк", "банку", "банки", "банкомат", "банкомату", "гроші", "обмінник"
        )
        add(
            6, "пошта", "пошту", "пошти", "поштове", "відділення", "посилка", "посилку"
        )
        add(
            7, "парковка", "парковку", "паркінг", "припаркуватись", "припаркуватися", "стоянка"
        )
        add(
            8, "готель", "готелю", "готелі", "ночівля", "переночувати", "хостел", "мотель"
        )
        add(
            9, "вокзал", "вокзалу", "автовокзал", "автобус", "транспорт", "зупинка",
            "зупинку", "аеропорт", "аеропорту"
        )
        add(
            10, "автосервіс", "автосервісу", "шиномонтаж", "ремонт", "автомийка", "мийка",
            "запчастини"
        )
        add(
            11, "школа", "школу", "університет", "освіта", "коледж", "дитсадок", "садочок"
        )
        add(
            12, "спорт", "спортзал", "стадіон", "басейн", "фітнес"
        )
        add(
            13, "музей", "музею", "театр", "кіно", "кінотеатр", "культура", "бібліотека"
        )
        add(
            14, "ринок", "ринку", "базар", "базару"
        )
    }

    fun categoryName(category: Int): String = CATEGORY_NAMES.getOrNull(category).orEmpty()

    /** Understands what the user wants: a search, the nearest place or a route. */
    fun analyze(raw: String): Analysis {
        val base = raw.trim().lowercase(Locale.ROOT)
        if (base.isEmpty()) return Analysis(Intent.SEARCH, "", null, false, "")
        val rawTokens = base.split(Regex("[\\s,;]+")).filter { it.isNotEmpty() }
        val keys = rawTokens.map { keyOf(it) }
        val near = keys.any { it in NEAR_WORDS }
        val nav = keys.any { it in NAV_WORDS } ||
            base.startsWith("як доїхати") || base.startsWith("як дістатися")
        var category: Int? = null
        for (k in keys) {
            val c = CATEGORY_SYNONYMS[k]
            if (c != null) {
                category = c
                break
            }
        }
        val kept = ArrayList<String>()
        for (i in rawTokens.indices) {
            val k = keys[i]
            if (k in NEAR_WORDS || k in NAV_WORDS || k in FILLER_WORDS) continue
            kept.add(rawTokens[i].trim('.', '?', '!'))
        }
        val cleaned = kept.joinToString(" ").trim().ifEmpty { base.trim() }
        val intent = when {
            nav -> Intent.NAVIGATE
            near -> Intent.NEARBY
            else -> Intent.SEARCH
        }
        val note = when {
            nav -> "ШІ: готую маршрут"
            near && category != null -> "ШІ: шукаю поруч — ${categoryName(category).lowercase(Locale.ROOT)}"
            near -> "ШІ: шукаю найближче поруч"
            category != null -> "ШІ: пошук за категорією «${categoryName(category).lowercase(Locale.ROOT)}»"
            else -> ""
        }
        return Analysis(intent, cleaned, category, near || intent == Intent.NEARBY, note)
    }

    /** Removes category words from a request: "аптека Київ" -> "Київ". */
    fun removeCategoryWords(text: String): String {
        val tokens = text.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        return tokens.filter { keyOf(it) !in CATEGORY_SYNONYMS }.joinToString(" ")
    }

    private fun keyOf(token: String): String =
        token.replace("'", "").replace("\u2019", "").replace("\u02bc", "").replace("`", "")
            .trim('.', '?', '!', ',', ';')

    /** Latin input like "Kyiv" or "Khreshchatyk" becomes Ukrainian text for the search. */
    fun prepare(raw: String): String {
        val t = raw.trim()
        if (!hasLatin(t) || hasCyrillic(t)) return t
        return transliterateLatin(t)
    }

    private fun hasLatin(s: String): Boolean = s.any { it in 'a'..'z' || it in 'A'..'Z' }

    private fun hasCyrillic(s: String): Boolean =
        s.any { Character.UnicodeBlock.of(it) == Character.UnicodeBlock.CYRILLIC }

    fun transliterateLatin(text: String): String {
        val s = text.lowercase(Locale.ROOT)
        val sb = StringBuilder()
        var i = 0
        val digraphs = arrayOf(
            "shch" to "щ", "zh" to "ж", "kh" to "х", "ch" to "ч", "sh" to "ш",
            "ts" to "ц", "yu" to "ю", "ya" to "я", "ye" to "є", "yi" to "ї", "dz" to "дз"
        )
        while (i < s.length) {
            var matched = false
            val prev = if (i > 0) s[i - 1] else ' '
            for ((lat, cyr) in digraphs) {
                if (!s.startsWith(lat, i)) continue
                // "Kyiv" is к-и-ї-в, not к-ї-в: "yi" after a consonant is two letters.
                // At the end of a word it gives "ий" as in "Kryvyi" -> "Кривий".
                if (lat == "yi") {
                    if (i + 2 == s.length) {
                        sb.append("ий")
                        i += 2
                        matched = true
                        break
                    }
                    if (prev !in "аеєиіїоуюяaeiouy") {
                        sb.append("иї")
                        i += 2
                        matched = true
                        break
                    }
                }
                sb.append(cyr)
                i += lat.length
                matched = true
                break
            }
            if (matched) continue
            sb.append(
                when (s[i]) {
                    'a' -> "а"; 'b' -> "б"; 'v' -> "в"; 'h' -> "г"; 'g' -> "г"
                    'd' -> "д"; 'e' -> "е"; 'z' -> "з"; 'y' -> "и"; 'i' -> "і"
                    'k' -> "к"; 'l' -> "л"; 'm' -> "м"; 'n' -> "н"; 'o' -> "о"
                    'p' -> "п"; 'r' -> "р"; 's' -> "с"; 't' -> "т"; 'u' -> "у"
                    'f' -> "ф"; 'c' -> "ц"; 'j' -> "й"; 'w' -> "в"; 'x' -> "кс"
                    'q' -> "к"; else -> s[i].toString()
                }
            )
            i++
        }
        return sb.toString()
    }

    /**
     * Query variants: the original words plus common Ukrainian case forms
     * ("Києва" -> "Київ", "Львова" -> "Львів", "Одеси" -> "Одес", "Дніпра" -> "Дніпр").
     */
    fun queryVariants(cleaned: String): List<String> {
        val words = cleaned.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf(cleaned)
        if (words.size > 3) return listOf(cleaned)
        var acc = listOf("")
        for (w in words) {
            val opts = wordVariants(w)
            val next = ArrayList<String>(acc.size * opts.size)
            for (a in acc) for (o in opts) next.add(if (a.isEmpty()) o else "$a $o")
            acc = next.distinct().take(16)
        }
        return acc
    }

    private fun wordVariants(w: String): List<String> {
        if (w.length < 4 || w.any { it.isDigit() }) return listOf(w)
        val out = LinkedHashSet<String>()
        out.add(w)
        for (e in listOf("ова", "ову", "ові", "ева", "еву", "еві", "єва", "єву", "єві")) {
            if (w.endsWith(e) && w.length >= e.length + 2) {
                out.add(w.dropLast(e.length) + "ів")
            }
        }
        if (w.contains('є')) {
            val t = w.replace('є', 'ї')
            out.add(t)
            if (t.last() in "ауіияе") out.add(t.dropLast(1))
        }
        if (w.last() in "ауіияе") out.add(w.dropLast(1))
        return out.toList()
    }

    /** Damerau-Levenshtein distance with an early exit above [max]. */
    fun editDistance(a: String, b: String, max: Int = 2): Int {
        if (a == b) return 0
        val la = a.length
        val lb = b.length
        if (kotlin.math.abs(la - lb) > max) return max + 1
        var prevPrev: IntArray? = null
        var prev = IntArray(lb + 1) { it }
        for (i in 1..la) {
            val cur = IntArray(lb + 1)
            cur[0] = i
            var rowMin = i
            for (j in 1..lb) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    prevPrev?.let { pp -> v = minOf(v, pp[j - 2] + 1) }
                }
                cur[j] = v
                if (v < rowMin) rowMin = v
            }
            if (rowMin > max) return max + 1
            prevPrev = prev
            prev = cur
        }
        return prev[lb]
    }
}

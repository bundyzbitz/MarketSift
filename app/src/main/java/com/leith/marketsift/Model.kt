package com.leith.marketsift

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer

/** One listing as read from a Marketplace results tile. */
data class Listing(
    val id: String,
    val url: String,
    val title: String,
    val price: Double?,
    val priceText: String,
    val location: String,
    val extra: String,
    val img: String,
    val outside: Boolean,
    val order: Int,
) {
    var km: Double? = null      // distance from the search centre, once geocoded
    var isNew = false
}

/** Everything the user set on the search screen. */
data class Search(
    var q: String = "",
    var must: String = "",
    var any: String = "",
    var not: String = "",
    var min: String = "",
    var max: String = "",
    var radiusKm: Int = 40,
    var useGps: Boolean = true,
    var place: String = "",
    var fbRegion: String = "sydney",
    var cond: MutableSet<String> = mutableSetOf(),
    var days: String = "",
    var sort: Int = 0,
    var titleOnly: Boolean = true,
    var hideUnknownLoc: Boolean = false,
    var yearMin: String = "",
    var yearMax: String = "",
) {
    fun key(): String = listOf(q, must, any, not, min, max, radiusKm, useGps, place, fbRegion, cond.sorted(), days, yearMin, yearMax).joinToString("|").lowercase()

    /** The year range as numbers (swapped if typed backwards), or null when not set. */
    fun years(): Pair<Int, Int>? {
        var a = yearMin.trim().toIntOrNull(); var b = yearMax.trim().toIntOrNull()
        if (a == null && b == null) return null
        if (a != null && b != null && a > b) { val t = a; a = b; b = t }
        return (a ?: 1900) to (b ?: 2100)
    }

    /** The page MarketSift loads in its background browser. */
    fun fbUrl(): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8")
        val p = mutableListOf("query=" + e(q.trim()), "exact=true", "sortBy=creation_time_descend")
        var lo = min.trim(); var hi = max.trim()
        if (lo.isNotEmpty() && hi.isNotEmpty() && (lo.toDoubleOrNull() ?: 0.0) > (hi.toDoubleOrNull() ?: 0.0)) { val t = lo; lo = hi; hi = t }
        if (lo.isNotEmpty()) p += "minPrice=" + e(lo)
        if (hi.isNotEmpty()) p += "maxPrice=" + e(hi)
        if (cond.isNotEmpty()) p += "itemCondition=" + e(cond.sorted().joinToString(","))
        if (days.isNotEmpty()) p += "daysSinceListed=$days"
        if (radiusKm > 0) p += "radius=$radiusKm"
        years()?.let { (a, b) -> if (a > 1900) p += "minYear=$a"; if (b < 2100) p += "maxYear=$b" }
        val region = fbRegion.trim().lowercase().replace(Regex("[^a-z0-9-]"), "").ifEmpty { "sydney" }
        return "https://www.facebook.com/marketplace/$region/search/?" + p.joinToString("&")
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put("q", q); put("must", must); put("any", any); put("not", not); put("min", min); put("max", max)
        put("radiusKm", radiusKm); put("useGps", useGps); put("place", place); put("fbRegion", fbRegion)
        put("cond", JSONArray(cond.toList())); put("days", days); put("sort", sort)
        put("titleOnly", titleOnly); put("hideUnknownLoc", hideUnknownLoc)
        put("yearMin", yearMin); put("yearMax", yearMax)
    }

    companion object {
        fun fromJson(o: JSONObject) = Search(
            o.optString("q"), o.optString("must"), o.optString("any"), o.optString("not"),
            o.optString("min"), o.optString("max"), o.optInt("radiusKm", 40), o.optBoolean("useGps", true),
            o.optString("place"), o.optString("fbRegion", "sydney"),
            o.optJSONArray("cond")?.let { a -> (0 until a.length()).map { a.getString(it) }.toMutableSet() } ?: mutableSetOf(),
            o.optString("days"), o.optInt("sort", 0), o.optBoolean("titleOnly", true), o.optBoolean("hideUnknownLoc", false),
            o.optString("yearMin"), o.optString("yearMax"),
        )

        private val YEAR = Regex("(?<![\\d.,$])(19[5-9]\\d|20[0-4]\\d)(?![\\d.,]|\\s?(?:km|mm|cc|kg|w)\\b)", RegexOption.IGNORE_CASE)

        /** The model year in a listing title ("2008 BMW 3 Series" -> 2008), or null. */
        fun yearOf(title: String): Int? = YEAR.find(title)?.value?.toIntOrNull()
    }
}

/** Strict text matching: every required word must be present; quoted text is an exact phrase. */
object Match {
    private sealed class Term { data class Word(val w: String) : Term(); data class Phrase(val p: String) : Term() }

    fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")
            .replace(Regex("[^a-z0-9.]+"), " ").trim()

    fun stem(w: String): String = when {
        w.length > 4 && w.endsWith("es") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") -> w.dropLast(1)
        else -> w
    }

    private fun terms(s: String): List<Term> {
        val out = mutableListOf<Term>()
        Regex("\"([^\"]+)\"|(\\S+)").findAll(s).forEach { m ->
            val ph = m.groupValues[1]
            if (ph.isNotEmpty()) { val n = norm(ph); if (n.isNotEmpty()) out += Term.Phrase(n) }
            else norm(m.groupValues[2]).split(' ').filter { it.isNotEmpty() }.forEach { out += Term.Word(stem(it)) }
        }
        return out
    }

    private fun hit(t: Term, text: String, words: List<String>): Boolean = when (t) {
        is Term.Phrase -> " $text ".contains(" ${t.p} ")
        // model numbers / anything with digits must match exactly (stops 3060 matching 3070)
        is Term.Word -> if (t.w.any { it.isDigit() }) words.any { it == t.w || stem(it) == t.w }
                        else words.any { stem(it).startsWith(t.w) }
    }

    class Compiled(s: Search) {
        private val must = terms(s.q + " " + s.must)
        private val any = terms(s.any)
        private val not = terms(s.not)
        fun ok(text: String): Boolean {
            val n = norm(text); val w = n.split(' ').filter { it.isNotEmpty() }
            if (must.any { !hit(it, n, w) }) return false
            if (any.isNotEmpty() && any.none { hit(it, n, w) }) return false
            if (not.any { hit(it, n, w) }) return false
            return true
        }
    }
}

/** Turns the raw text lines of a results tile into a Listing. */
object TileParser {
    private val PRICE = Regex("^(?:AU)?A?\\$\\s?([\\d,]+(?:\\.\\d+)?)")
    private val FREE = Regex("^free$", RegexOption.IGNORE_CASE)
    private val LOC = Regex("^[A-Za-z][A-Za-z .'-]+,\\s?(NSW|VIC|QLD|ACT|SA|WA|TAS|NT|[A-Z]{2})$")
    private val KM = Regex("^[\\d.,]+\\s?[Kk]?\\s?(km|mi|miles)$")

    fun parse(id: String, img: String, lines: List<String>, outside: Boolean, order: Int): Listing? {
        var price: Double? = null; var priceText = ""
        val rest = mutableListOf<String>()
        for (l in lines) {
            val pm = PRICE.find(l)
            if (pm != null) { if (price == null) { price = pm.groupValues[1].replace(",", "").toDoubleOrNull(); priceText = "$" + pm.groupValues[1] }; continue }
            if (FREE.matches(l)) { if (price == null) { price = 0.0; priceText = "Free" }; continue }
            if (l.equals("sponsored", true) || l.equals("just listed", true)) continue
            rest += l
        }
        if (rest.isEmpty()) return null
        var loc = rest.lastOrNull { LOC.matches(it) } ?: ""
        if (loc.isEmpty() && rest.size >= 2 && !KM.matches(rest.last())) loc = rest.last()
        val others = rest.filter { it != loc }
        val title = others.firstOrNull() ?: rest.first()
        val extra = others.drop(1).joinToString(" · ")
        return Listing(id, "https://www.facebook.com/marketplace/item/$id/", title, price, priceText, loc, extra, img, outside, order)
    }
}

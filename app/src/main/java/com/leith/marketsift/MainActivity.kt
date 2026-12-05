package com.leith.marketsift

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class MainActivity : Activity(), Scraper.Callback {

    // ---- colours ----
    private val ACC = Color.parseColor("#FF5A1F")
    private val INK = Color.parseColor("#1B1A1F")
    private val MUTE = Color.parseColor("#6B6772")
    private val BG = Color.parseColor("#F6F4EF")
    private val LINE = Color.parseColor("#E4E0D8")

    private lateinit var prefs: android.content.SharedPreferences
    private lateinit var geo: Geo
    private lateinit var scraper: Scraper
    private lateinit var scrapeWeb: WebView
    private lateinit var detailWeb: WebView
    private val main = Handler(Looper.getMainLooper())

    private lateinit var searchScreen: ScrollView
    private lateinit var resultsScreen: LinearLayout
    private lateinit var webScreen: LinearLayout
    private var screen = 0 // 0 search, 1 results, 2 web
    private var webReturnTo = 0
    private var webIsLogin = false

    private var search = Search()
    private var raw: List<Listing> = emptyList()
    private var shown: List<Listing> = emptyList()
    private var origin: DoubleArray? = null
    private var originName = ""
    private var seenBefore: Set<String>? = null

    // search form widgets
    private lateinit var fQ: EditText; private lateinit var fMust: EditText; private lateinit var fAny: EditText; private lateinit var fNot: EditText
    private lateinit var fYMin: EditText; private lateinit var fYMax: EditText
    private lateinit var fMin: EditText; private lateinit var fMax: EditText; private lateinit var fPlace: EditText; private lateinit var fRegion: EditText
    private lateinit var fGps: RadioButton; private lateinit var fSuburb: RadioButton
    private lateinit var fRadius: SeekBar; private lateinit var fRadiusLbl: TextView
    private lateinit var fDays: Spinner; private lateinit var fTitleOnly: CheckBox; private lateinit var fHideUnknown: CheckBox
    private val fCond = LinkedHashMap<String, CheckBox>()
    private lateinit var savedBox: LinearLayout

    // results widgets
    private lateinit var rTitle: TextView; private lateinit var rStatus: TextView; private lateinit var rSort: Spinner
    private lateinit var rList: ListView; private lateinit var rMore: Button; private lateinit var rEmpty: TextView
    private lateinit var adapter: ResultsAdapter

    // web widgets
    private lateinit var wTitle: TextView; private lateinit var wAction: Button

    private val DAYS = listOf("" to "Any time", "1" to "Last 24 hours", "7" to "Last 7 days", "30" to "Last 30 days")
    private val SORTS = listOf("Newest", "Price: low to high", "Price: high to low", "Nearest")
    private val CONDS = listOf("new" to "New", "used_like_new" to "Like new", "used_good" to "Good", "used_fair" to "Fair")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("app", MODE_PRIVATE)
        geo = Geo(this)
        search = prefs.getString("last", null)?.let { runCatching { Search.fromJson(org.json.JSONObject(it)) }.getOrNull() } ?: Search()

        val root = FrameLayout(this)
        scrapeWeb = WebView(this)
        root.addView(scrapeWeb, FrameLayout.LayoutParams(-1, -1))
        val cover = FrameLayout(this).apply { setBackgroundColor(BG); isClickable = true }
        root.addView(cover, FrameLayout.LayoutParams(-1, -1))
        searchScreen = buildSearch(); resultsScreen = buildResults(); webScreen = buildWeb()
        cover.addView(searchScreen, FrameLayout.LayoutParams(-1, -1))
        cover.addView(resultsScreen, FrameLayout.LayoutParams(-1, -1))
        cover.addView(webScreen, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        root.fitsSystemWindows = true

        scraper = Scraper(scrapeWeb, this)
        scraper.setup()
        fillForm(search)
        renderSaved()
        show(0)
    }

    // ================= screens =================

    private fun show(s: Int) {
        screen = s
        searchScreen.visibility = if (s == 0) View.VISIBLE else View.GONE
        resultsScreen.visibility = if (s == 1) View.VISIBLE else View.GONE
        webScreen.visibility = if (s == 2) View.VISIBLE else View.GONE
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when (screen) {
            2 -> if (detailWeb.canGoBack() && !webIsLogin) detailWeb.goBack() else closeWeb()
            1 -> { scraper.stop(); show(0) }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun buildSearch(): ScrollView {
        val col = vcol(pad = 18)
        col.addView(text("MarketSift", 30f, bold = true, color = INK))
        col.addView(text("Strict Marketplace search. Only shows listings that actually match.", 15f, color = MUTE), lp(top = 2, bottom = 14))

        fQ = edit("What are you looking for?", big = true)
        fQ.imeOptions = EditorInfo.IME_ACTION_SEARCH
        fQ.setOnEditorActionListener { _, a, _ -> if (a == EditorInfo.IME_ACTION_SEARCH) { runSearch(); true } else false }
        col.addView(fQ)
        fTitleOnly = check("Every search word must be in the listing title")
        col.addView(fTitleOnly, lp(top = 6))

        col.addView(label("Where"))
        val rg = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        fGps = RadioButton(this).apply { id = View.generateViewId(); text = "My location"; textSize = 15f }
        fSuburb = RadioButton(this).apply { id = View.generateViewId(); text = "Suburb"; textSize = 15f }
        rg.addView(fGps); rg.addView(fSuburb)
        col.addView(rg)
        fPlace = edit("e.g. Penrith NSW")
        col.addView(fPlace, lp(top = 4))
        rg.setOnCheckedChangeListener { _, id -> fPlace.visibility = if (id == fSuburb.id) View.VISIBLE else View.GONE }

        fRadiusLbl = label("")
        col.addView(fRadiusLbl)
        fRadius = SeekBar(this).apply { max = 40 } // steps of 5 km, 0 = no limit
        fRadius.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { radiusLabel() }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        col.addView(fRadius, lp(h = 44))
        fHideUnknown = check("Hide listings whose suburb can't be located")
        col.addView(fHideUnknown)

        col.addView(label("Price (AUD)"))
        val pr = LinearLayout(this)
        fMin = edit("Min", number = true); fMax = edit("Max", number = true)
        pr.addView(fMin, LinearLayout.LayoutParams(0, -2, 1f)); pr.addView(space(10)); pr.addView(fMax, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(pr)

        col.addView(label("Year (optional, for vehicles)"))
        col.addView(text("Reads the year from the listing title. Listings with no year in the title are hidden while this is set.", 13f, color = MUTE))
        val yr = LinearLayout(this)
        fYMin = edit("From, e.g. 2006", number = true); fYMax = edit("To, e.g. 2012", number = true)
        yr.addView(fYMin, LinearLayout.LayoutParams(0, -2, 1f)); yr.addView(space(10)); yr.addView(fYMax, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(yr, lp(top = 4))

        col.addView(label("Must also include"))
        col.addView(text("All of these. Put \"quotes\" round an exact phrase.", 13f, color = MUTE))
        fMust = edit("e.g. 18v \"brushless\""); col.addView(fMust, lp(top = 4))
        col.addView(label("At least one of"))
        fAny = edit("optional, e.g. wrx sti"); col.addView(fAny)
        col.addView(label("Exclude"))
        fNot = edit("e.g. wanted broken parts case box"); col.addView(fNot)

        col.addView(label("Condition (none ticked = any)"))
        val c1 = LinearLayout(this); val c2 = LinearLayout(this)
        CONDS.forEachIndexed { i, (k, v) -> val cb = check(v); fCond[k] = cb; (if (i < 2) c1 else c2).addView(cb, LinearLayout.LayoutParams(0, -2, 1f)) }
        col.addView(c1); col.addView(c2)

        col.addView(label("Listed"))
        fDays = spinner(DAYS.map { it.second }); col.addView(fDays, lp(h = 48))

        col.addView(label("Facebook region"))
        col.addView(text("The city Facebook searches in, as in its web address (sydney, newcastle, wollongong…). MarketSift does the distance filtering itself.", 13f, color = MUTE))
        fRegion = edit("sydney"); col.addView(fRegion, lp(top = 4))

        col.addView(button("Search", primary = true) { runSearch() }, lp(top = 20, h = 56))
        val row = LinearLayout(this)
        row.addView(button("Save search") { saveSearch() }, LinearLayout.LayoutParams(0, dp(48), 1f))
        row.addView(space(10))
        row.addView(button("Facebook login") { openLogin(0) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        col.addView(row, lp(top = 10))

        col.addView(text("Saved searches", 20f, bold = true, color = INK), lp(top = 26, bottom = 6))
        savedBox = vcol(pad = 0); col.addView(savedBox)
        col.addView(text("MarketSift reads Marketplace through your own Facebook login, the same as browsing it. Your searches and logins stay on this phone.", 12f, color = MUTE), lp(top = 22, bottom = 30))
        return ScrollView(this).apply { addView(col); setBackgroundColor(BG) }
    }

    private fun buildResults(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(6), dp(12), dp(6)) }
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "‹ Edit"; setTextColor(ACC); textSize = 16f; isAllCaps = false; setOnClickListener { scraper.stop(); show(0) } })
        rTitle = text("", 19f, bold = true, color = INK).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        bar.addView(rTitle, LinearLayout.LayoutParams(0, -2, 1f))
        col.addView(bar)
        val bar2 = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(16), 0, dp(10), dp(6)) }
        rStatus = text("", 13f, color = MUTE)
        bar2.addView(rStatus, LinearLayout.LayoutParams(0, -2, 1f))
        rSort = spinner(SORTS)
        rSort.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) { if (search.sort != pos) { search.sort = pos; refilter() } }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        bar2.addView(rSort, LinearLayout.LayoutParams(dp(170), dp(44)))
        col.addView(bar2)
        col.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, 1))

        val frame = FrameLayout(this)
        rList = ListView(this).apply { divider = null; setPadding(0, dp(4), 0, dp(4)); clipToPadding = false }
        adapter = ResultsAdapter()
        rMore = button("Load more") { scraper.more(); rMore.isEnabled = false }
        val foot = FrameLayout(this).apply { setPadding(dp(16), dp(10), dp(16), dp(24)); addView(rMore, FrameLayout.LayoutParams(-1, dp(48))) }
        rList.addFooterView(foot, null, false)
        rList.adapter = adapter
        frame.addView(rList, FrameLayout.LayoutParams(-1, -1))
        rEmpty = text("", 15f, color = MUTE).apply { gravity = Gravity.CENTER; setPadding(dp(30), dp(60), dp(30), 0); visibility = View.GONE }
        frame.addView(rEmpty, FrameLayout.LayoutParams(-1, -2))
        col.addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    private fun buildWeb(): LinearLayout {
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.WHITE) }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(6), dp(8), dp(6)); setBackgroundColor(BG) }
        bar.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "‹ Back"; setTextColor(ACC); textSize = 16f; isAllCaps = false; setOnClickListener { closeWeb() } })
        wTitle = text("", 16f, bold = true, color = INK).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END }
        bar.addView(wTitle, LinearLayout.LayoutParams(0, -2, 1f))
        wAction = button("", primary = true) {}
        bar.addView(wAction, LinearLayout.LayoutParams(-2, dp(42)))
        col.addView(bar)
        detailWeb = WebView(this)
        @Suppress("SetJavaScriptEnabled")
        detailWeb.settings.javaScriptEnabled = true
        detailWeb.settings.domStorageEnabled = true
        detailWeb.settings.setSupportZoom(true)
        detailWeb.settings.builtInZoomControls = true
        detailWeb.settings.displayZoomControls = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(detailWeb, true)
        detailWeb.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean = handleLink(req.url)
        }
        col.addView(detailWeb, LinearLayout.LayoutParams(-1, 0, 1f))
        return col
    }

    /** Links Messenger and the Facebook app use (fb-messenger://, intent://, m.me) go out to those apps. */
    private fun handleLink(u: Uri): Boolean {
        val s = u.toString()
        val host = u.host ?: ""
        val external = !(s.startsWith("http://") || s.startsWith("https://")) || host == "m.me" || host.endsWith("messenger.com")
        if (!external) return false
        // never bounce into the Facebook app: stay on the page (Messenger is the only app we hand off to)
        val fbApp = s.startsWith("fb://") || s.startsWith("fb:") ||
            (s.startsWith("intent:") && runCatching { Intent.parseUri(s, Intent.URI_INTENT_SCHEME).let { it.`package` == "com.facebook.katana" || it.scheme == "fb" } }.getOrDefault(false))
        if (fbApp) {
            if (s.startsWith("intent:")) runCatching { Intent.parseUri(s, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()?.let { detailWeb.loadUrl(it) }
            return true
        }
        try {
            val i = if (s.startsWith("intent:")) Intent.parseUri(s, Intent.URI_INTENT_SCHEME) else Intent(Intent.ACTION_VIEW, u)
            i.addCategory(Intent.CATEGORY_BROWSABLE)
            startActivity(i)
        } catch (e: Exception) {
            if (s.startsWith("intent:")) runCatching { Intent.parseUri(s, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url") }.getOrNull()?.let { detailWeb.loadUrl(it) }
            else toast("No app installed to open that link")
        }
        return true
    }

    // ================= search =================

    private fun readForm(): Search = search.copy(
        q = fQ.text.toString().trim(), must = fMust.text.toString(), any = fAny.text.toString(), not = fNot.text.toString(),
        min = fMin.text.toString().trim(), max = fMax.text.toString().trim(), radiusKm = fRadius.progress * 5,
        useGps = fGps.isChecked, place = fPlace.text.toString().trim(), fbRegion = fRegion.text.toString().trim().ifEmpty { "sydney" },
        cond = fCond.filterValues { it.isChecked }.keys.toMutableSet(), days = DAYS[fDays.selectedItemPosition].first,
        titleOnly = fTitleOnly.isChecked, hideUnknownLoc = fHideUnknown.isChecked,
        yearMin = fYMin.text.toString().trim(), yearMax = fYMax.text.toString().trim(),
    )

    private fun fillForm(s: Search) {
        fQ.setText(s.q); fMust.setText(s.must); fAny.setText(s.any); fNot.setText(s.not); fMin.setText(s.min); fMax.setText(s.max)
        fPlace.setText(s.place); fRegion.setText(s.fbRegion)
        if (s.useGps) fGps.isChecked = true else fSuburb.isChecked = true
        fPlace.visibility = if (s.useGps) View.GONE else View.VISIBLE
        fRadius.progress = s.radiusKm / 5; radiusLabel()
        fCond.forEach { (k, cb) -> cb.isChecked = s.cond.contains(k) }
        fDays.setSelection(DAYS.indexOfFirst { it.first == s.days }.coerceAtLeast(0))
        fTitleOnly.isChecked = s.titleOnly; fHideUnknown.isChecked = s.hideUnknownLoc
        fYMin.setText(s.yearMin); fYMax.setText(s.yearMax)
    }

    private fun radiusLabel() { val k = fRadius.progress * 5; fRadiusLbl.text = if (k == 0) "Distance: no limit" else "Distance: within $k km" }

    private fun runSearch() {
        val s = readForm()
        if (s.q.isEmpty()) { fQ.error = "Type what you're after"; fQ.requestFocus(); return }
        if (!s.useGps && s.place.isEmpty() && s.radiusKm > 0) { fPlace.error = "Type a suburb, or pick My location"; fPlace.requestFocus(); return }
        search = s
        prefs.edit().putString("last", s.toJson().toString()).apply()
        hideKeyboard()
        raw = emptyList(); shown = emptyList(); photos.clear(); adapter.notifyDataSetChanged()
        seenBefore = prefs.getStringSet("seen:" + s.key(), null)?.toSet()
        rTitle.text = s.q; rSort.setSelection(s.sort); rEmpty.visibility = View.GONE; rMore.isEnabled = false
        show(1)
        origin = null; originName = ""
        if (s.radiusKm > 0) {
            rStatus.text = "Finding your location…"
            if (s.useGps) withLocationPermission { ok ->
                if (!ok) { toast("No location permission: distance filter is off"); go(s) }
                else geo.myLocation { p -> origin = p; if (p == null) toast("Couldn't get your location: distance filter is off") else geo.placeName(p) { n -> originName = n; refilter() }; go(s) }
            } else geo.lookup(s.place) { p -> origin = p; originName = s.place; if (p == null) toast("Couldn't find \"${s.place}\": distance filter is off"); go(s) }
        } else go(s)
    }

    private fun go(s: Search) {
        val o = origin
        // a little wider than the filter, so listings whose suburb centre sits just outside aren't lost
        val r = if (s.radiusKm > 0) (s.radiusKm * 1.25).toInt() + 5 else 0
        scraper.start(s.fbUrl(), o?.get(0), o?.get(1), r)
    }

    private fun refilter() {
        val s = search
        val m = Match.Compiled(s)
        val lo = s.min.toDoubleOrNull() ?: Double.NEGATIVE_INFINITY
        val hi = s.max.toDoubleOrNull() ?: Double.POSITIVE_INFINITY
        val (minP, maxP) = if (lo > hi) hi to lo else lo to hi
        val o = origin
        val yrs = s.years()
        var offTopic = 0; var tooFar = 0
        val out = ArrayList<Listing>()
        for (l in raw) {
            if (l.outside) { offTopic++; continue }
            val text = if (s.titleOnly) l.title + " " + l.extra else l.title + " " + l.extra + " " + l.location
            if (!m.ok(text)) { offTopic++; continue }
            if (l.price != null && (l.price < minP || l.price > maxP)) { offTopic++; continue }
            if (yrs != null) { val y = Search.yearOf(l.title); if (y == null || y < yrs.first || y > yrs.second) { offTopic++; continue } }
            if (o != null && s.radiusKm > 0) {
                l.km = null
                if (l.location.isNotEmpty()) {
                    val c = geo.cached(l.location)
                    if (c == null) geo.lookup(l.location) { main.post { refilter() } }
                    else if (c !== Geo.NOT_FOUND) l.km = geo.km(o, c)
                }
                val km = l.km
                if (km == null && s.hideUnknownLoc) { tooFar++; continue }
                if (km != null && km > s.radiusKm) { tooFar++; continue }
            }
            l.isNew = seenBefore?.contains(l.id) == false
            out += l
        }
        when (s.sort) {
            1 -> out.sortWith(compareBy<Listing> { it.price ?: Double.MAX_VALUE }.thenBy { it.order })
            2 -> out.sortWith(compareByDescending<Listing> { it.price ?: -1.0 }.thenBy { it.order })
            3 -> out.sortWith(compareBy<Listing> { it.km ?: Double.MAX_VALUE }.thenBy { it.order })
            else -> out.sortBy { it.order }
        }
        shown = out
        adapter.notifyDataSetChanged()
        val where = if (o != null && s.radiusKm > 0) " within ${s.radiusKm} km of ${originName.ifEmpty { "you" }}" else ""
        rStatus.text = "${out.size} match$where · ${offTopic} off-topic hidden" + (if (tooFar > 0) " · $tooFar too far" else "")
    }

    // ---- scraper callbacks ----
    override fun onItems(raw: List<Listing>) { this.raw = raw; refilter() }
    override fun onStatus(text: String) { if (shown.isEmpty()) rStatus.text = text }
    override fun onLoginNeeded() { toast("Log in to Facebook once, then tap Done"); openLogin(1) }
    override fun onDone(total: Int, endReached: Boolean) {
        refilter()
        rMore.isEnabled = !endReached
        rMore.text = if (endReached) "That's everything Facebook returned" else "Load more"
        if (shown.isEmpty()) {
            rEmpty.visibility = View.VISIBLE
            rEmpty.text = if (total == 0) "Facebook returned nothing for this search. Check the Facebook region on the search screen, or that you're logged in."
                          else "Facebook returned $total listings and none actually matched. Try fewer required words or a bigger distance."
        } else rEmpty.visibility = View.GONE
        val key = "seen:" + search.key()
        prefs.edit().putStringSet(key, (prefs.getStringSet(key, emptySet()) ?: emptySet()) + raw.map { it.id }).apply()
    }

    // ================= web pane =================

    private fun openListing(l: Listing) {
        webIsLogin = false; webReturnTo = 1
        wTitle.text = listOf(l.priceText, l.title).filter { it.isNotEmpty() }.joinToString(" · ")
        wAction.text = "Share"
        wAction.setOnClickListener {
            val i = Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, listOf(l.title, l.priceText, l.url).filter { it.isNotEmpty() }.joinToString("\n"))
            try { startActivity(Intent.createChooser(i, "Share listing")) } catch (e: ActivityNotFoundException) { toast("Nothing to share with") }
        }
        // desktop version of the page: it shows the listing and messages the seller in place,
        // instead of bouncing you into the Facebook app
        detailWeb.settings.userAgentString = DESKTOP_UA
        detailWeb.loadUrl(l.url)
        show(2)
    }

    private fun openLogin(returnTo: Int) {
        webIsLogin = true; webReturnTo = returnTo
        wTitle.text = "Log in to Facebook"
        wAction.text = "Done"
        wAction.setOnClickListener { closeWeb(); if (returnTo == 1) runSearch() }
        detailWeb.settings.userAgentString = null
        detailWeb.loadUrl("https://m.facebook.com/login/")
        show(2)
    }

    private fun closeWeb() {
        CookieManager.getInstance().flush()
        detailWeb.stopLoading(); detailWeb.loadUrl("about:blank")
        show(webReturnTo)
    }

    // ================= saved searches =================

    private fun savedList(): MutableList<Search> {
        val a = runCatching { JSONArray(prefs.getString("saved", "[]")) }.getOrElse { JSONArray() }
        return (0 until a.length()).map { Search.fromJson(a.getJSONObject(it)) }.toMutableList()
    }

    private fun storeSaved(l: List<Search>) { prefs.edit().putString("saved", JSONArray(l.map { it.toJson() }).toString()).apply(); renderSaved() }

    private fun saveSearch() {
        val s = readForm()
        if (s.q.isEmpty()) { fQ.error = "Type what you're after"; return }
        val l = savedList(); l.removeAll { it.key() == s.key() }; l.add(0, s); storeSaved(l); toast("Saved")
    }

    private fun renderSaved() {
        savedBox.removeAllViews()
        val l = savedList()
        if (l.isEmpty()) { savedBox.addView(text("Nothing saved yet. Saved searches mark listings you haven't seen before as NEW.", 14f, color = MUTE)); return }
        l.forEachIndexed { i, s ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(8), 0, dp(8)) }
            val t = vcol(pad = 0)
            t.addView(text(s.q, 16f, bold = true, color = INK))
            val bits = listOfNotNull(
                if (s.min.isNotEmpty() || s.max.isNotEmpty()) "$" + s.min.ifEmpty { "0" } + "–" + s.max.ifEmpty { "any" } else null,
                if (s.radiusKm > 0) "${s.radiusKm} km of " + (if (s.useGps) "me" else s.place) else null,
                s.not.takeIf { it.isNotBlank() }?.let { "not: $it" })
            t.addView(text(bits.joinToString(" · ").ifEmpty { s.fbRegion }, 13f, color = MUTE))
            row.addView(t, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button("Run", primary = true) { fillForm(s); runSearch() }, LinearLayout.LayoutParams(-2, dp(42)))
            row.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply { text = "✕"; setTextColor(MUTE); setOnClickListener { val m = savedList(); m.removeAt(i); storeSaved(m) } }, LinearLayout.LayoutParams(dp(48), dp(42)))
            row.setOnClickListener { fillForm(s); searchScreen.smoothScrollTo(0, 0) }
            savedBox.addView(row)
            savedBox.addView(View(this).apply { setBackgroundColor(LINE) }, LinearLayout.LayoutParams(-1, 1))
        }
    }

    // ================= results list =================

    /** Every photo of each listing, once fetched (null = couldn't be read). */
    private val photos = HashMap<String, List<String>?>()

    override fun onPhotos(id: String, urls: List<String>?) {
        photos[id] = urls
        adapter.notifyDataSetChanged()
    }

    /** Two cards per row: big photo, a strip of 5 more photos, then price / title / place. */
    private inner class ResultsAdapter : BaseAdapter() {
        override fun getCount() = (shown.size + 1) / 2
        override fun getItem(p: Int) = p
        override fun getItemId(p: Int) = p.toLong()
        override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
            val row = (cv as? LinearLayout) ?: makeRow()
            for (k in 0..1) {
                val card = row.getChildAt(k * 2) as LinearLayout
                val l = shown.getOrNull(p * 2 + k)
                if (l == null) { card.visibility = View.INVISIBLE; card.setOnClickListener(null); continue }
                card.visibility = View.VISIBLE
                bind(card, l)
            }
            return row
        }

        private fun bind(card: LinearLayout, l: Listing) {
            card.setOnClickListener { openListing(l) }
            val main = card.getChildAt(0) as ImageView
            val strip = card.getChildAt(1) as LinearLayout
            val t = card.getChildAt(2) as LinearLayout
            Images.load(l.img, main)
            val all = photos[l.id]
            if (!photos.containsKey(l.id)) scraper.photos(l.id)
            // photos 2-6 (the first is the big one); empty slots stay blank
            val rest = all?.let { list -> list.filter { it != l.img }.let { if (it.size == list.size) list.drop(1) else it } } ?: emptyList()
            for (i in 0 until 5) {
                val iv = strip.getChildAt(i * 2) as ImageView
                val u = rest.getOrNull(i)
                if (u != null) { iv.alpha = 1f; Images.load(u, iv, small = true) } else { iv.tag = null; iv.setImageDrawable(null); iv.alpha = if (all == null) 1f else 0.35f }
            }
            val count = when {
                all == null && photos.containsKey(l.id) -> "photos ?"
                all == null -> "photos…"
                all.size <= 1 -> "ONLY 1 PHOTO"
                else -> "${all.size} photos"
            }
            (t.getChildAt(0) as TextView).text = (if (l.isNew) "NEW  " else "") + l.priceText.ifEmpty { "No price" }
            (t.getChildAt(1) as TextView).text = l.title
            (t.getChildAt(2) as TextView).text = listOfNotNull(l.location.ifEmpty { null }, l.km?.let { "%.0f km".format(it) }).joinToString(" · ")
            val c = t.getChildAt(3) as TextView
            c.text = listOfNotNull(count, l.extra.ifEmpty { null }).joinToString(" · ")
            c.setTextColor(if (all != null && all.size <= 1) ACC else MUTE)
        }

        private fun makeRow(): LinearLayout {
            val row = LinearLayout(this@MainActivity).apply {
                setPadding(dp(10), dp(6), dp(10), dp(6))
                layoutParams = AbsListView.LayoutParams(-1, -2)
            }
            row.addView(makeCard(), LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(space(10))
            row.addView(makeCard(), LinearLayout.LayoutParams(0, -2, 1f))
            return row
        }

        private fun makeCard(): LinearLayout {
            val card = vcol(pad = 0)
            card.isClickable = true
            card.background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(LINE), null, null)
            card.addView(SquareImage(this@MainActivity, 10f * resources.displayMetrics.density), LinearLayout.LayoutParams(-1, -2))
            val strip = LinearLayout(this@MainActivity).apply { setPadding(0, dp(3), 0, 0) }
            for (i in 0 until 5) {
                if (i > 0) strip.addView(space(3))
                strip.addView(SquareImage(this@MainActivity, 3f * resources.displayMetrics.density), LinearLayout.LayoutParams(0, -2, 1f))
            }
            card.addView(strip, LinearLayout.LayoutParams(-1, -2))
            val t = vcol(pad = 0).apply { setPadding(dp(2), dp(6), dp(2), dp(8)) }
            t.addView(text("", 17f, bold = true, color = INK))
            t.addView(text("", 14f, color = INK).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END })
            t.addView(text("", 12f, color = MUTE).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            t.addView(text("", 12f, bold = true, color = MUTE).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            card.addView(t)
            return card
        }
    }

    /** Small image loader for listing thumbnails. */
    private object Images {
        private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) { override fun sizeOf(k: String, b: Bitmap) = b.byteCount }
        private val exec = Executors.newFixedThreadPool(4)
        private val main = Handler(Looper.getMainLooper())
        fun load(url: String, iv: ImageView, small: Boolean = false) {
            iv.tag = url
            if (url.isEmpty()) { iv.setImageDrawable(null); return }
            cache.get(url)?.let { iv.setImageBitmap(it); return }
            iv.setImageDrawable(null)
            exec.execute {
                val b = try {
                    val c = URL(url).openConnection() as HttpURLConnection
                    c.connectTimeout = 10000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", DESKTOP_UA)
                    c.inputStream.use { s -> BitmapFactory.decodeStream(s, null, BitmapFactory.Options().apply { inSampleSize = if (small) 4 else 2 }) }
                } catch (e: Exception) { null }
                if (b != null) { cache.put(url, b); main.post { if (iv.tag == url) iv.setImageBitmap(b) } }
                else main.post { if (iv.tag == url) iv.tag = null }
            }
        }
    }

    // ================= permissions =================

    private var permCb: ((Boolean) -> Unit)? = null
    private fun withLocationPermission(cb: (Boolean) -> Unit) {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) { cb(true); return }
        permCb = cb
        requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 7)
    }
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        super.onRequestPermissionsResult(code, perms, res)
        if (code == 7) { val ok = res.any { it == PackageManager.PERMISSION_GRANTED }; permCb?.invoke(ok); permCb = null }
    }

    override fun onPause() { super.onPause(); CookieManager.getInstance().flush() }

    // ================= little UI helpers =================

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun lp(top: Int = 0, bottom: Int = 0, h: Int = -2) = LinearLayout.LayoutParams(-1, if (h > 0) dp(h) else h).apply { topMargin = dp(top); bottomMargin = dp(bottom) }
    private fun vcol(pad: Int) = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad)) }
    private fun space(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(dp(w), 1) }
    private fun text(s: String, size: Float, bold: Boolean = false, color: Int = INK) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color); if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private fun label(s: String) = text(s, 15f, bold = true, color = INK).apply { setPadding(0, dp(16), 0, dp(6)) }
    private fun edit(hint: String, number: Boolean = false, big: Boolean = false) = EditText(this).apply {
        this.hint = hint; textSize = if (big) 19f else 16f; setTextColor(INK); setHintTextColor(MUTE); isSingleLine = true
        inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setPadding(dp(14), dp(if (big) 14 else 11), dp(14), dp(if (big) 14 else 11))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.WHITE); setStroke(dp(1), LINE) }
    }
    private fun check(s: String) = CheckBox(this).apply { text = s; textSize = 15f; setTextColor(INK); buttonTintList = android.content.res.ColorStateList.valueOf(ACC) }
    private fun spinner(items: List<String>) = Spinner(this).apply {
        adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, items)
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.WHITE); setStroke(dp(1), LINE) }
    }
    private fun button(s: String, primary: Boolean = false, click: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; textSize = 16f; typeface = Typeface.DEFAULT_BOLD; stateListAnimator = null
        setTextColor(if (primary) Color.WHITE else INK)
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (primary) ACC else Color.WHITE); if (!primary) setStroke(dp(1), LINE) }
        setPadding(dp(16), 0, dp(16), 0)
        setOnClickListener { click() }
    }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    private fun hideKeyboard() { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(window.decorView.windowToken, 0) }
}

/** An image that is always as tall as it is wide, with rounded corners and a grey placeholder. */
class SquareImage(ctx: Context, radius: Float) : ImageView(ctx) {
    init {
        scaleType = ScaleType.CENTER_CROP
        background = GradientDrawable().apply { cornerRadius = radius; setColor(Color.parseColor("#E4E0D8")) }
        clipToOutline = true
    }
    override fun onMeasure(w: Int, h: Int) { super.onMeasure(w, w); setMeasuredDimension(measuredWidth, measuredWidth) }
}

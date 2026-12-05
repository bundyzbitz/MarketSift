package com.leith.marketsift

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

/**
 * Gets Marketplace results through a WebView that stays behind the app's own screens.
 *
 * Fast mode: once Facebook's page fires its own "load more results" request, the app copies
 * that request and sends it itself — with your exact GPS point and distance — paging straight
 * through the results as data. No scrolling, no images, no waiting for the page to draw.
 *
 * Fallback: if that request can't be caught, it reads the results tiles off the page while
 * scrolling, like before.
 */
class Scraper(private val web: WebView, private val cb: Callback) {

    interface Callback {
        fun onItems(raw: List<Listing>)
        fun onStatus(text: String)
        fun onLoginNeeded()
        fun onDone(total: Int, endReached: Boolean)
        /** All photo URLs of one listing, or null if they couldn't be read. */
        fun onPhotos(id: String, urls: List<String>?)
    }

    private val h = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, Listing>()
    private var job = 0
    private var stale = 0
    private var rounds = 0
    private var maxRounds = 0
    private var loaded = false

    // fast mode state
    private var api = false
    private var cursor: String? = null
    private var hasNext = false
    private var pages = 0
    private var pageLimit = 0
    private var overrides = JSONObject()

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun setup() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.userAgentString = DESKTOP_UA
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.blockNetworkImage = true          // the hidden page never needs its pictures: much faster
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(Bridge(), "MSBridge")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                return !(u.startsWith("https://") || u.startsWith("http://"))
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { loaded = false }
            override fun onPageFinished(view: WebView, url: String) {
                view.evaluateJavascript(HOOK, null)
                if (loaded) return
                loaded = true
                val my = job
                h.postDelayed({ if (my == job) step(my) }, 1500)
            }
        }
    }

    /**
     * Start a fresh search. [lat]/[lng]/[radiusKm] are sent to Facebook in fast mode so it
     * searches around the right place, not wherever it thinks you are.
     */
    fun start(url: String, lat: Double?, lng: Double?, radiusKm: Int) {
        job++
        found.clear(); stale = 0; rounds = 0; maxRounds = 12
        photoQueue.clear(); photoAsked.clear(); photoBusy = 0
        api = false; cursor = null; hasNext = false; pages = 0; pageLimit = 25
        overrides = JSONObject()
        if (lat != null && lng != null) {
            overrides.put("filter_location_latitude", lat)
            overrides.put("filter_location_longitude", lng)
            overrides.put("latitude", lat)
            overrides.put("longitude", lng)
        }
        if (radiusKm > 0) overrides.put("filter_radius_km", radiusKm)
        cb.onStatus("Loading Marketplace…")
        web.stopLoading()
        web.loadUrl(url)
    }

    /** Fetch further results. */
    fun more() {
        job++
        val my = job
        if (api) {
            pageLimit = pages + 15
            cb.onStatus("Loading more…")
            h.post { apiPage(my) }
        } else {
            stale = 0; rounds = 0; maxRounds = 10
            cb.onStatus("Loading more…")
            h.post { step(my) }
        }
    }

    fun stop() { job++; web.stopLoading() }

    // ---------------- fallback: read tiles while scrolling ----------------

    private fun step(my: Int) {
        if (my != job) return
        web.evaluateJavascript(EXTRACT) { res ->
            if (my != job) return@evaluateJavascript
            val o = try { JSONObject(res) } catch (e: Exception) { null }
            if (o == null) { finish(my, false); return@evaluateJavascript }
            if (o.optBoolean("login")) { job++; cb.onLoginNeeded(); return@evaluateJavascript }
            val items = o.optJSONArray("items")
            val before = found.size
            if (items != null) for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val id = it.optString("id")
                if (id.isEmpty() || found.containsKey(id)) continue
                val la = it.optJSONArray("lines")
                val lines = if (la == null) emptyList() else (0 until la.length()).map { k -> la.getString(k) }
                TileParser.parse(id, it.optString("img"), lines, it.optBoolean("outside"), found.size)?.let { l -> found[id] = l }
            }
            if (found.size > before) { stale = 0; cb.onItems(found.values.toList()) } else stale++
            rounds++
            // Facebook's own "load more" request has been caught: switch to fast mode
            if (o.optBoolean("tpl")) {
                job++
                val me = job
                api = true; cursor = null; hasNext = true; pages = 0
                cb.onStatus("Fast mode: reading results directly…")
                apiPage(me)
                return@evaluateJavascript
            }
            cb.onStatus("Read ${found.size} listings from Facebook…")
            val end = o.optBoolean("end")
            if (stale >= 4 || end || rounds >= maxRounds || found.size >= 600) { finish(my, stale >= 4 || end); return@evaluateJavascript }
            web.evaluateJavascript(SCROLL, null)
            h.postDelayed({ step(my) }, 2000)
        }
    }

    // ---------------- fast mode ----------------

    private fun apiPage(my: Int) {
        if (my != job) return
        val c = cursor?.let { JSONObject.quote(it) } ?: "null"
        web.evaluateJavascript("window.__ms && window.__ms.page($c, ${overrides}, $my);", null)
        // safety net if Facebook never answers
        val p = pages
        h.postDelayed({ if (my == job && pages == p) { cb.onStatus("Facebook stopped answering"); finish(my, false) } }, 20000)
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onPage(tag: Int, json: String) { h.post { gotPage(tag, json) } }
        @JavascriptInterface
        fun onPhotos(id: String, json: String) { h.post { gotPhotos(id, json) } }
    }

    // ---------------- extra photos for each shown listing ----------------

    private val photoQueue = ArrayDeque<String>()
    private val photoAsked = HashSet<String>()
    private var photoBusy = 0

    /** Ask for a listing's photos (a few at a time, in the background). */
    fun photos(id: String) {
        if (!photoAsked.add(id)) return
        photoQueue.addLast(id); pumpPhotos()
    }

    private fun pumpPhotos() {
        while (photoBusy < 3 && photoQueue.isNotEmpty()) {
            val q = JSONObject.quote(photoQueue.removeFirst())
            photoBusy++
            web.evaluateJavascript("window.__ms ? window.__ms.photos($q) : MSBridge.onPhotos($q, 'null');", null)
        }
    }

    private fun gotPhotos(id: String, json: String) {
        photoBusy = (photoBusy - 1).coerceAtLeast(0)
        val urls = try {
            if (json == "null") null else org.json.JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } }
        } catch (e: Exception) { null }
        if (urls == null) photoAsked.remove(id) // allow a retry later
        cb.onPhotos(id, urls)
        pumpPhotos()
    }

    private fun gotPage(my: Int, json: String) {
        if (my != job) return
        val o = try { JSONObject(json) } catch (e: Exception) { JSONObject().put("err", "bad reply") }
        val items = o.optJSONArray("items")
        val n = items?.length() ?: 0
        if (o.has("err") && n == 0) {
            // fast mode refused: carry on the old way with whatever we have
            if (pages == 0) { api = false; job++; val me = job; stale = 0; rounds = 0; maxRounds = 10; cb.onStatus("Reading the page instead…"); web.evaluateJavascript(SCROLL, null); h.postDelayed({ step(me) }, 2000) }
            else finish(my, false)
            return
        }
        pages++
        if (items != null) for (i in 0 until items.length()) {
            val it = items.getJSONObject(i)
            if (it.optBoolean("sold")) continue
            val id = it.optString("id")
            if (id.isEmpty() || found.containsKey(id)) continue
            val amount = it.optString("amount").toDoubleOrNull()
            val fmt = it.optString("fmt")
            val priceText = when {
                fmt.isNotEmpty() -> fmt.replace("A$", "$").replace("AU$", "$")
                amount == null -> ""
                amount == 0.0 -> "Free"
                else -> "$" + String.format("%,.0f", amount)
            }
            val city = it.optString("city"); val state = it.optString("state")
            val loc = listOf(city, state).filter { s -> s.isNotEmpty() }.joinToString(", ")
            found[id] = Listing(id, "https://www.facebook.com/marketplace/item/$id/", it.optString("title"),
                amount, priceText, loc, it.optString("extra"), it.optString("img"), false, found.size)
        }
        cb.onItems(found.values.toList())
        cursor = o.optString("next").takeIf { o.has("next") && !o.isNull("next") && it.isNotEmpty() }
        hasNext = o.optBoolean("has") && cursor != null
        cb.onStatus("Read ${found.size} listings…")
        if (!hasNext) { finish(my, true); return }
        if (pages >= pageLimit || found.size >= 1500) { finish(my, false); return }
        h.postDelayed({ apiPage(my) }, 350)
    }

    private fun finish(my: Int, endReached: Boolean) {
        if (my != job) return
        job++
        cb.onItems(found.values.toList())
        cb.onDone(found.size, endReached)
    }

    companion object {
        private const val SCROLL = "window.scrollTo(0, document.body.scrollHeight);"

        /**
         * Installed on the page: watches for Facebook's own Marketplace search request, keeps a copy,
         * and can re-send it with a different cursor / location, handing results back to the app.
         */
        val HOOK = """
(function(){
  if (window.__ms) return;
  var ms = window.__ms = {tpl:null, busy:false};
  function name(b){ try { return new URLSearchParams(b).get('fb_api_req_friendly_name') || ''; } catch(e){ return ''; } }
  function grab(url, body, headers){
    if (ms.busy || typeof body !== 'string' || String(url).indexOf('/api/graphql') < 0) return;
    var n = name(body);
    if (!/marketplace/i.test(n) || !/search/i.test(n)) return;
    var isPage = /pagination/i.test(n);
    if (ms.tpl && ms.tpl.page && !isPage) return;
    ms.tpl = {url:String(url), body:body, headers:headers||{}, page:isPage, name:n};
  }
  var X = XMLHttpRequest.prototype, oo = X.open, os = X.send, oh = X.setRequestHeader;
  X.open = function(m,u){ this.__u = u; this.__h = {}; return oo.apply(this, arguments); };
  X.setRequestHeader = function(k,v){ try { this.__h[k] = v; } catch(e){} return oh.apply(this, arguments); };
  X.send = function(b){ try { grab(this.__u, b, this.__h); } catch(e){} return os.apply(this, arguments); };
  var of = window.fetch;
  if (of) window.fetch = function(i, init){
    try {
      var u = typeof i === 'string' ? i : (i && i.url), hd = {};
      if (init && init.headers) { if (init.headers.forEach) init.headers.forEach(function(v,k){ hd[k]=v; }); else for (var k in init.headers) hd[k]=init.headers[k]; }
      grab(u, init && init.body, hd);
    } catch(e){}
    return of.apply(this, arguments);
  };
  ms.parse = function(txt){
    txt = String(txt).replace(/^for \(;;\);/, '');
    var items = [], next = null, has = false, err = null, seen = {};
    txt.split('\n').forEach(function(line){
      line = line.trim(); if (!line) return;
      var j; try { j = JSON.parse(line); } catch(e){ return; }
      if (j.errors && !j.data) err = JSON.stringify(j.errors).slice(0, 300);
      (function walk(o){
        if (!o || typeof o !== 'object') return;
        if (Array.isArray(o)) { for (var a=0;a<o.length;a++) walk(o[a]); return; }
        if (o.marketplace_listing_title !== undefined && o.id) { if (!seen[o.id]) { seen[o.id]=1; items.push(o); } return; }
        if (o.page_info && o.page_info.end_cursor !== undefined && next === null) { next = o.page_info.end_cursor; has = !!o.page_info.has_next_page; }
        for (var k in o) walk(o[k]);
      })(j);
    });
    var out = items.map(function(l){
      var pr = l.listing_price || {}, loc = (l.location && l.location.reverse_geocode) || {};
      var ph = l.primary_listing_photo && l.primary_listing_photo.image && l.primary_listing_photo.image.uri;
      var subs = (l.custom_sub_titles_with_rendering_flags || []).map(function(s){ return s && s.subtitle; }).filter(Boolean);
      return {id:String(l.id), title:l.marketplace_listing_title || '', amount: pr.amount != null ? String(pr.amount) : '',
              fmt: pr.formatted_amount || '', city: loc.city || '', state: loc.state || '', img: ph || '',
              sold: !!(l.is_sold || l.is_pending), extra: subs.join(' · ')};
    });
    return JSON.stringify({items:out, next:next, has:has, err:(out.length ? null : err)});
  };
  ms.photos = function(id){
    of.call(window, '/marketplace/item/' + id + '/', {credentials:'include'})
      .then(function(r){ return r.text(); })
      .then(function(h){
        var urls = [], seen = {};
        function add(u){ u = u.split('\\/').join('/'); if (!seen[u]) { seen[u] = 1; urls.push(u); } }
        var key = '"listing_photos":[', i = h.indexOf(key);
        if (i >= 0) {
          var s = i + key.length - 1, d = 0, e = s;
          for (; e < h.length; e++) { var c = h.charAt(e); if (c === '[') d++; else if (c === ']') { d--; if (d === 0) { e++; break; } } }
          var seg = h.slice(s, e);
          try { JSON.parse(seg).forEach(function(p){ var u = p && p.image && p.image.uri; if (u) add(u); }); }
          catch (x) { var re = /"uri":"(https:[^"]+)"/g, m; while ((m = re.exec(seg))) add(m[1]); }
        }
        MSBridge.onPhotos(id, i >= 0 ? JSON.stringify(urls) : 'null');
      })
      .catch(function(){ MSBridge.onPhotos(id, 'null'); });
  };
  ms.page = function(cursor, ov, tag){
    var t = ms.tpl; if (!t) { MSBridge.onPage(tag, JSON.stringify({err:'no request caught'})); return; }
    try {
      var p = new URLSearchParams(t.body), v = JSON.parse(p.get('variables') || '{}');
      v.cursor = cursor;
      (function setk(o){
        if (!o || typeof o !== 'object') return;
        for (var k in o) {
          if (Object.prototype.hasOwnProperty.call(ov, k) && (o[k] === null || typeof o[k] !== 'object')) o[k] = ov[k];
          else setk(o[k]);
        }
      })(v);
      p.set('variables', JSON.stringify(v));
      var hd = {}; for (var k in t.headers) hd[k] = t.headers[k];
      hd['content-type'] = 'application/x-www-form-urlencoded';
      ms.busy = true;
      of.call(window, t.url, {method:'POST', body:p.toString(), headers:hd, credentials:'include'})
        .then(function(r){ return r.text(); })
        .then(function(txt){ ms.busy = false; MSBridge.onPage(tag, ms.parse(txt)); })
        .catch(function(e){ ms.busy = false; MSBridge.onPage(tag, JSON.stringify({err:String(e)})); });
    } catch(e) { ms.busy = false; MSBridge.onPage(tag, JSON.stringify({err:String(e)})); }
  };
})();
""".trimIndent()

        /** Reads every result tile currently on the page. Returns an object (serialised as JSON). */
        private val EXTRACT = """
(function(){
  var LINK='a[href*="/marketplace/item/"]';
  var marker=null, hs=document.querySelectorAll('span,h2,h3,div[role="heading"]');
  for (var i=0;i<hs.length;i++){ var h=hs[i]; if(h.childElementCount>2) continue;
    var t=(h.textContent||'').toLowerCase();
    if(t.length<80 && /outside your search|results from outside|you might also like|related to your search/.test(t)){marker=h;break;} }
  var out=[], seen={}, as=document.querySelectorAll(LINK);
  for (var j=0;j<as.length;j++){ var a=as[j];
    var m=(a.getAttribute('href')||'').match(/\/marketplace\/item\/(\d+)/); if(!m||seen[m[1]]) continue; seen[m[1]]=1;
    var img=a.querySelector('img');
    var lines=(a.innerText||'').split('\n').map(function(s){return s.trim();}).filter(function(s){return s;});
    var outside=!!(marker && (marker.compareDocumentPosition(a) & Node.DOCUMENT_POSITION_FOLLOWING));
    out.push({id:m[1], img: img ? (img.getAttribute('src')||'') : '', lines:lines, outside:outside});
  }
  var login = out.length===0 && !!document.querySelector('input[name="pass"], form[action*="login"]');
  var end = /no listings found|we couldn.t find any results|no results/i.test((document.body.innerText||'').slice(0,20000)) && out.length===0;
  return {items:out, login:login, end:end, url:location.href, tpl: !!(window.__ms && window.__ms.tpl)};
})()
""".trimIndent()
    }
}

package com.leith.marketsift

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject

const val DESKTOP_UA =
    "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

/**
 * Drives a WebView that stays behind the app's own screens. It loads the Marketplace search
 * with your Facebook login, scrolls it like a person would, and reads each result tile.
 * Nothing is sent anywhere except to Facebook itself.
 */
class Scraper(private val web: WebView, private val cb: Callback) {

    interface Callback {
        fun onItems(raw: List<Listing>)
        fun onStatus(text: String)
        fun onLoginNeeded()
        fun onDone(total: Int, endReached: Boolean)
    }

    private val h = Handler(Looper.getMainLooper())
    private val found = LinkedHashMap<String, Listing>()
    private var job = 0
    private var stale = 0
    private var rounds = 0
    private var maxRounds = 0
    private var loaded = false

    @SuppressLint("SetJavaScriptEnabled")
    fun setup() {
        val s = web.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.userAgentString = DESKTOP_UA
        s.useWideViewPort = true
        s.loadWithOverviewMode = true
        s.loadsImagesAutomatically = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                return !(u.startsWith("https://") || u.startsWith("http://"))
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { loaded = false }
            override fun onPageFinished(view: WebView, url: String) {
                if (loaded) return
                loaded = true
                val my = job
                h.postDelayed({ if (my == job) step(my) }, 2500)
            }
        }
    }

    /** Start a fresh search. */
    fun start(url: String, rounds: Int = 10) {
        job++
        found.clear(); stale = 0; this.rounds = 0; maxRounds = rounds
        cb.onStatus("Loading Marketplace…")
        web.stopLoading()
        web.loadUrl(url)
    }

    /** Scroll further down the same results to fetch more. */
    fun more(rounds: Int = 8) {
        job++
        stale = 0; this.rounds = 0; maxRounds = rounds
        val my = job
        cb.onStatus("Loading more…")
        h.post { step(my) }
    }

    fun stop() { job++; web.stopLoading() }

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
            cb.onStatus("Read ${found.size} listings from Facebook…")
            val end = o.optBoolean("end")
            if (stale >= 3 || end || rounds >= maxRounds || found.size >= 600) { finish(my, stale >= 3 || end); return@evaluateJavascript }
            web.evaluateJavascript(SCROLL, null)
            h.postDelayed({ step(my) }, 1800)
        }
    }

    private fun finish(my: Int, endReached: Boolean) {
        if (my != job) return
        cb.onItems(found.values.toList())
        cb.onDone(found.size, endReached)
    }

    companion object {
        private const val SCROLL = "window.scrollTo(0, document.body.scrollHeight);"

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
    out.push({id:m[1], img: img ? (img.currentSrc||img.src||'') : '', lines:lines, outside:outside});
  }
  var login = out.length===0 && !!document.querySelector('input[name="pass"], form[action*="login"]');
  var end = /no listings found|we couldn.t find any results|no results/i.test((document.body.innerText||'').slice(0,20000)) && out.length===0;
  return {items:out, login:login, end:end, url:location.href};
})()
""".trimIndent()
    }
}

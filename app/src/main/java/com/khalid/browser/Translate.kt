package com.khalid.browser

import android.content.Context
import android.webkit.WebView
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

// =====================================================================
// 2.2.0: page translation. The page is translated in place (its own layout, links and scripts keep
// working), by Google Translate, with Browser's own bar instead of Google's banner or proxy page.
// The part of the page on screen is translated first, then the rest; content that appears later
// (infinite scroll, opened menus) is translated as it arrives.
// =====================================================================

/** One language: its code for Google Translate, its English name and its own name. */
data class Lang(val code: String, val english: String, val native: String)

object Langs {
    val all = listOf(
        Lang("ar", "Arabic", "العربية"), Lang("en", "English", "English"), Lang("fr", "French", "Français"),
        Lang("es", "Spanish", "Español"), Lang("de", "German", "Deutsch"), Lang("it", "Italian", "Italiano"),
        Lang("pt", "Portuguese", "Português"), Lang("nl", "Dutch", "Nederlands"), Lang("tr", "Turkish", "Türkçe"),
        Lang("ru", "Russian", "Русский"), Lang("uk", "Ukrainian", "Українська"), Lang("pl", "Polish", "Polski"),
        Lang("zh-CN", "Chinese (Simplified)", "简体中文"), Lang("zh-TW", "Chinese (Traditional)", "繁體中文"),
        Lang("ja", "Japanese", "日本語"), Lang("ko", "Korean", "한국어"), Lang("hi", "Hindi", "हिन्दी"),
        Lang("ur", "Urdu", "اردو"), Lang("fa", "Persian", "فارسی"), Lang("he", "Hebrew", "עברית"),
        Lang("id", "Indonesian", "Bahasa Indonesia"), Lang("ms", "Malay", "Bahasa Melayu"), Lang("th", "Thai", "ไทย"),
        Lang("vi", "Vietnamese", "Tiếng Việt"), Lang("bn", "Bengali", "বাংলা"), Lang("sw", "Swahili", "Kiswahili"),
        Lang("el", "Greek", "Ελληνικά"), Lang("sv", "Swedish", "Svenska"), Lang("no", "Norwegian", "Norsk"),
        Lang("da", "Danish", "Dansk"), Lang("fi", "Finnish", "Suomi"), Lang("cs", "Czech", "Čeština"),
        Lang("ro", "Romanian", "Română"), Lang("hu", "Hungarian", "Magyar"), Lang("bg", "Bulgarian", "Български"),
        Lang("sr", "Serbian", "Српски"), Lang("hr", "Croatian", "Hrvatski"), Lang("sk", "Slovak", "Slovenčina"),
        Lang("az", "Azerbaijani", "Azərbaycan"), Lang("kk", "Kazakh", "Қазақ"), Lang("uz", "Uzbek", "Oʻzbek"),
        Lang("am", "Amharic", "አማርኛ"), Lang("ha", "Hausa", "Hausa"), Lang("so", "Somali", "Soomaali"),
        Lang("ta", "Tamil", "தமிழ்"), Lang("te", "Telugu", "తెలుగు"), Lang("pa", "Punjabi", "ਪੰਜਾਬੀ"),
        Lang("tl", "Filipino", "Filipino"), Lang("ca", "Catalan", "Català"), Lang("eu", "Basque", "Euskara"),
    )

    /** "en-US" -> "en"; keeps the two Chinese scripts apart; old Java codes become the current ones. */
    fun norm(code: String?): String {
        val c = code.orEmpty().trim().replace('_', '-')
        if (c.isBlank()) return ""
        val l = c.substringBefore('-').lowercase()
        return when (l) {
            "zh" -> if (c.contains("TW", true) || c.contains("HK", true) || c.contains("Hant", true)) "zh-TW" else "zh-CN"
            "iw" -> "he"; "in" -> "id"; "nb", "nn" -> "no"; "fil" -> "tl"
            else -> l
        }
    }

    fun of(code: String?): Lang? { val n = norm(code); return all.firstOrNull { it.code == n } }
    fun name(code: String?): String = of(code)?.english ?: norm(code).uppercase()
    fun same(a: String?, b: String?): Boolean { val x = norm(a); val y = norm(b); return x.isNotBlank() && (x == y || x.substringBefore('-') == y.substringBefore('-') && x != "zh-CN" && x != "zh-TW") }
}

enum class TrStatus { Off, Working, Done, Failed }

/** Translation state of one tab (Compose reads it, so the bar follows by itself). */
class TrTab {
    var status by mutableStateOf(TrStatus.Off)
    var target by mutableStateOf("")
    var source by mutableStateOf("")
    var showOriginal by mutableStateOf(false)
    var progress by mutableFloatStateOf(0f)
    var gen by mutableIntStateOf(0)
    /** Pages opened from a translated page in this tab are translated too (like Chrome). */
    var sticky = false
    var total = 0
    var done = 0
    val langVotes = HashMap<String, Int>()
}

/** Splits texts into requests: at most [maxItems] texts and about [maxChars] characters each, order kept. */
object TrBatch {
    fun split(texts: List<String>, maxItems: Int = 60, maxChars: Int = 4000): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = 0; var chars = 0
        for (i in texts.indices) {
            val n = texts[i].length
            if (i > start && (i - start >= maxItems || chars + n > maxChars)) { out.add(start until i); start = i; chars = 0 }
            chars += n
        }
        if (start < texts.size) out.add(start until texts.size)
        return out
    }

    /** Google sometimes sends entities back; the page needs plain text. */
    fun unescape(s: String): String = if (!s.contains('&')) s else s
        .replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&nbsp;", "\u00A0").replace("&amp;", "&")
}

object Translator {
    /** The tab whose translate bar is open (-1 = none). */
    var barTab by mutableStateOf(-1)
    var picker by mutableStateOf(false)

    private val pool = Executors.newFixedThreadPool(3) { r -> Thread(r, "translate").apply { isDaemon = true } }
    private val cache = object : android.util.LruCache<String, String>(6000) {}
    private val offered = HashSet<String>()
    private const val P = "translate"

    private fun prefs(c: Context) = c.getSharedPreferences(P, Context.MODE_PRIVATE)
    fun target(c: Context): String = prefs(c).getString("target", null) ?: Langs.norm(deviceLang()).ifBlank { "en" }
    fun recents(c: Context): List<String> = prefs(c).getString("recent", "").orEmpty().split(',').filter { it.isNotBlank() }
    fun always(c: Context): Set<String> = prefs(c).getStringSet("always", emptySet()).orEmpty()
    fun setAlways(c: Context, src: String, on: Boolean) {
        val s = always(c).toMutableSet(); if (on) s.add(Langs.norm(src)) else s.remove(Langs.norm(src))
        prefs(c).edit().putStringSet("always", s).apply()
    }
    private fun remember(c: Context, code: String) {
        val r = (listOf(code) + recents(c).filter { it != code }).take(4)
        prefs(c).edit().putString("target", code).putString("recent", r.joinToString(",")).apply()
    }

    /** From the page menu: open the bar, translating the page if it isn't yet. */
    fun open(st: BrowserState, tab: Tab) {
        if (tab.blank) return
        barTab = tab.id; picker = false
        if (tab.tr.status == TrStatus.Off || tab.tr.status == TrStatus.Failed) start(st, tab, target(st.store.app))
    }

    fun close() { barTab = -1; picker = false }

    /** Translate (or translate again into another language). */
    fun start(st: BrowserState, tab: Tab, to: String) {
        val v = tab.view ?: return
        val tr = tab.tr
        remember(st.store.app, to)
        tr.gen++; tr.target = to; tr.status = TrStatus.Working; tr.showOriginal = false
        tr.total = 0; tr.done = 0; tr.progress = 0f; tr.langVotes.clear(); tr.sticky = true
        val g = tr.gen
        runCatching {
            v.evaluateJavascript(JS + "window.__brT.start($g)") { r ->
                if (tr.gen == g && (r?.trim('"')?.toIntOrNull() ?: 0) == 0 && tr.total == 0) { tr.status = TrStatus.Done; tr.progress = 1f }
            }
        }
    }

    /** "Original" / "Translated" in the bar. */
    fun showOriginal(tab: Tab, original: Boolean) {
        tab.tr.showOriginal = original
        runCatching { tab.view?.evaluateJavascript("window.__brT&&window.__brT.show(${!original})", null) }
    }

    /** Back to the page as it was, and no more automatic translation in this tab. */
    fun stop(tab: Tab) {
        val tr = tab.tr
        tr.gen++; tr.status = TrStatus.Off; tr.sticky = false; tr.progress = 0f; tr.showOriginal = false
        runCatching { tab.view?.evaluateJavascript("window.__brT&&window.__brT.stop()", null) }
    }

    fun pageStarted(tab: Tab) {
        val tr = tab.tr
        tr.gen++
        if (tr.status != TrStatus.Off) { tr.status = TrStatus.Off; tr.progress = 0f; tr.showOriginal = false }
    }

    /** After a page loads: carry on translating in this tab, translate a language you chose "always" for, or offer once per site. */
    fun pageFinished(st: BrowserState, tab: Tab, view: WebView) {
        if (tab.blank || tab.tr.status != TrStatus.Off) return
        val url = tab.url
        if (!url.startsWith("http")) return
        val c = st.store.app
        val to = tab.tr.target.ifBlank { target(c) }
        if (tab.tr.sticky) { start(st, tab, to); return }
        runCatching {
            view.evaluateJavascript("(document.documentElement.lang||'')") { r ->
                val lang = Langs.norm(r?.trim('"'))
                if (lang.isBlank() || tab.url != url || tab.tr.status != TrStatus.Off) return@evaluateJavascript
                val target = target(c)
                if (Langs.same(lang, target)) return@evaluateJavascript
                if (lang in always(c)) { tab.tr.source = lang; start(st, tab, target); return@evaluateJavascript }
                if (tab.private || !offered.add(tab.host) || tab.id != st.activeId) return@evaluateJavascript
                st.notify("This page is in ${Langs.name(lang)}", "Translate") { barTab = tab.id; tab.tr.source = lang; start(st, tab, target) }
            }
        }
    }

    /** Texts from the page: [[id, text], ...]. Cached ones go back at once, the rest to Google in batches. */
    fun texts(tab: Tab, gen: Int, json: String) {
        val tr = tab.tr
        if (gen != tr.gen) return
        val a = runCatching { JSONArray(json) }.getOrNull() ?: return
        val to = tr.target
        val ids = ArrayList<Int>(); val texts = ArrayList<String>()
        val hits = JSONArray()
        for (i in 0 until a.length()) {
            val p = a.optJSONArray(i) ?: continue
            val id = p.optInt(0); val t = p.optString(1)
            if (t.isBlank()) continue
            val c = cache.get("$to\u0000$t")
            if (c != null) hits.put(JSONArray().put(id).put(c)) else { ids.add(id); texts.add(t) }
        }
        Bg.main.post {
            if (gen != tr.gen) return@post
            tr.total += hits.length() + ids.size
            if (hits.length() > 0) { tr.done += hits.length(); apply(tab, gen, hits) }
            progress(tab)
        }
        TrBatch.split(texts).forEach { r ->
            val bIds = ids.subList(r.first, r.last + 1).toList(); val bTexts = texts.subList(r.first, r.last + 1).toList()
            pool.execute { batch(tab, gen, to, bIds, bTexts) }
        }
    }

    private fun batch(tab: Tab, gen: Int, to: String, ids: List<Int>, texts: List<String>) {
        if (gen != tab.tr.gen) return
        var res: List<Pair<String, String>>? = null
        for (attempt in 0..2) {
            res = runCatching { request(texts, to) }.getOrNull()
            if (res != null || gen != tab.tr.gen) break
            Thread.sleep(800L * (attempt + 1))
        }
        val out = JSONArray()
        res?.forEachIndexed { i, (t, lang) ->
            cache.put("$to\u0000${texts[i]}", t)
            out.put(JSONArray().put(ids[i]).put(t))
            if (lang.isNotBlank()) synchronized(tab.tr.langVotes) { tab.tr.langVotes.merge(Langs.norm(lang), texts[i].length, Int::plus) }
        }
        Bg.main.post {
            val tr = tab.tr
            if (gen != tr.gen) return@post
            if (res == null) { tr.status = TrStatus.Failed; return@post }
            tr.done += ids.size
            synchronized(tr.langVotes) { tr.langVotes.maxByOrNull { it.value }?.key }?.let { if (tr.source != it) tr.source = it }
            apply(tab, gen, out)
            progress(tab)
        }
    }

    private fun progress(tab: Tab) {
        val tr = tab.tr
        if (tr.status == TrStatus.Failed) return
        tr.progress = if (tr.total == 0) 0f else tr.done.toFloat() / tr.total
        tr.status = if (tr.total > 0 && tr.done >= tr.total) TrStatus.Done else TrStatus.Working
    }

    private fun apply(tab: Tab, gen: Int, arr: JSONArray) {
        runCatching { tab.view?.evaluateJavascript("window.__brT&&window.__brT.apply($gen,$arr)", null) }
    }

    /** Google Translate, the same public endpoint Chrome's page translation falls back to. */
    fun request(texts: List<String>, to: String): List<Pair<String, String>> {
        val c = URL("https://translate.googleapis.com/translate_a/t?client=gtx&sl=auto&tl=${URLEncoder.encode(to, "UTF-8")}&format=text")
            .openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36")
            val body = texts.joinToString("&") { "q=" + URLEncoder.encode(it, "UTF-8") }
            c.outputStream.use { it.write(body.toByteArray()) }
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val raw = c.inputStream.bufferedReader(Charsets.UTF_8).readText()
            return parse(raw, texts.size)
        } finally { c.disconnect() }
    }

    fun parse(raw: String, n: Int): List<Pair<String, String>> {
        val a = JSONArray(raw)
        // one text can come back flat: ["text","en"]
        if (n == 1 && a.length() == 2 && a.opt(0) is String && a.opt(1) is String && a.optString(1).length <= 6) return listOf(TrBatch.unescape(a.getString(0)) to a.getString(1))
        if (a.length() != n) throw java.io.IOException("got ${a.length()} of $n")
        return (0 until n).map { i ->
            when (val e = a.get(i)) {
                is JSONArray -> TrBatch.unescape(e.optString(0)) to e.optString(1)
                else -> TrBatch.unescape(e.toString()) to ""
            }
        }
    }

    /** Runs in the page: finds its text, sends it in reading order, swaps in translations, keeps originals. */
    private const val JS = """(function(){if(window.__brT)return;
var T=window.__brT={nodes:[],orig:[],tr:[],sent:[],on:false,gen:-1,timer:0,obs:null};
var SKIP={SCRIPT:1,STYLE:1,NOSCRIPT:1,CODE:1,PRE:1,TEXTAREA:1,SVG:1,svg:1,MATH:1,math:1,KBD:1,SAMP:1,VAR:1,TEMPLATE:1,INPUT:1,SELECT:1,OPTION:1,IFRAME:1};
var L=/\p{L}/u;
function bad(el){for(;el&&el!==document.documentElement;el=el.parentElement){if(SKIP[el.tagName]||el.isContentEditable)return true;var t=el.getAttribute&&el.getAttribute('translate');if(t==='no')return true;if(el.classList&&el.classList.contains('notranslate'))return true;}return false;}
function collect(){var out=[];if(!document.body)return out;var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT,null),n;while((n=w.nextNode())){if(n.__brId!==undefined)continue;var v=n.nodeValue;if(!v||v.length>4500||!L.test(v))continue;if(bad(n.parentElement))continue;n.__brId=T.nodes.length;T.nodes.push(n);T.orig.push(v);T.tr.push(null);T.sent.push(-1);out.push(n.__brId);}return out;}
function top(i){try{var r=document.createRange();r.selectNodeContents(T.nodes[i]);var b=r.getBoundingClientRect();if(!b.width&&!b.height)return 3e6;return b.top;}catch(e){return 3e6;}}
function key(i){var t=top(i),h=innerHeight;if(t>=-60&&t<=h)return t;if(t>h&&t<2e6)return 1e6+t;if(t<-60)return 2e6-t;return t;}
function send(ids){ids=ids.filter(function(i){return T.sent[i]!==T.gen&&T.nodes[i].isConnected;});if(!ids.length)return 0;
if(ids.length<6000){var k={};ids.forEach(function(i){k[i]=key(i);});ids.sort(function(a,b){return k[a]-k[b];});}
for(var s=0;s<ids.length;s+=120){var part=[];ids.slice(s,s+120).forEach(function(i){T.sent[i]=T.gen;part.push([i,T.orig[i].trim()]);});try{BrowserApp.trText(T.gen,JSON.stringify(part));}catch(e){}}return ids.length;}
function setv(i,v){var n=T.nodes[i];if(n&&n.nodeValue!==v)n.nodeValue=v;}
function watch(){if(T.obs||!document.body)return;T.obs=new MutationObserver(function(ms){if(T.gen<0)return;var dirty=false;
for(var a=0;a<ms.length;a++){var m=ms[a];if(m.type==='characterData'){var n=m.target,i=n.__brId;if(i===undefined){dirty=true;continue;}var v=n.nodeValue;if(v===T.tr[i]||v===T.orig[i])continue;T.orig[i]=v;T.tr[i]=null;T.sent[i]=-1;dirty=true;}else if(m.addedNodes&&m.addedNodes.length)dirty=true;}
if(dirty&&!T.timer)T.timer=setTimeout(function(){T.timer=0;if(T.gen<0)return;collect();var ids=[];for(var i=0;i<T.nodes.length;i++)if(T.sent[i]!==T.gen)ids.push(i);send(ids);},450);});
T.obs.observe(document.body,{childList:true,subtree:true,characterData:true});}
T.start=function(g){T.gen=g;T.on=true;for(var i=0;i<T.tr.length;i++){T.tr[i]=null;setv(i,T.orig[i]);}collect();var all=[];for(var j=0;j<T.nodes.length;j++)all.push(j);var n=send(all);watch();return n;};
T.apply=function(g,arr){if(g!==T.gen)return;for(var k=0;k<arr.length;k++){var i=arr[k][0],o=T.orig[i];if(o===undefined)continue;var m=/^(\s*)[\s\S]*?(\s*)$/.exec(o);var v=m[1]+arr[k][1]+m[2];T.tr[i]=v;if(T.on)setv(i,v);}};
T.show=function(on){T.on=on;for(var i=0;i<T.nodes.length;i++)setv(i,on&&T.tr[i]!=null?T.tr[i]:T.orig[i]);};
T.stop=function(){T.show(false);T.gen=-1;};
})();"""
}

// ---------------------------------------------------------------------
// The bar: sits where the page bar is, in the page's own colour. Left: from → to (tap to pick a language).
// Middle: Original | Translated, with a solid pill that flows between them. Right: close.
// The language list grows out of the same bar.
// ---------------------------------------------------------------------
@Composable
fun TranslateBar(st: BrowserState, tab: Tab, c: Ink, modifier: Modifier) {
    val ctx = LocalContext.current
    val tr = tab.tr
    val target = tr.target.ifBlank { Translator.target(ctx) }
    Column(
        modifier.fillMaxWidth().navigationBarsPadding().imePadding().padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(27.dp)).background(c.fill)
            .animateContentSize(spring(dampingRatio = 1f, stiffness = 600f))
    ) {
        if (Translator.picker) LangPicker(st, tab, c, target)
        Box(Modifier.fillMaxWidth().height(58.dp)) {
            Row(Modifier.fillMaxWidth().fillMaxHeight().padding(start = 6.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).squish(0.96f) { Translator.picker = !Translator.picker }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    val from = when {
                        tr.status == TrStatus.Failed -> "Couldn't translate"
                        tr.source.isNotBlank() -> "From ${Langs.name(tr.source)}"
                        tr.status == TrStatus.Working -> "Detecting…"
                        else -> "Translate to"
                    }
                    T(from, 12.sp, 500, c.dim)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(Langs.of(target)?.native ?: Langs.name(target), 16.sp, 650, c.ink)
                        Spacer(Modifier.width(6.dp))
                        val turn by animateFloatAsState(if (Translator.picker) -90f else 90f, tween(220, easing = EaseOut), label = "chev")
                        Box(Modifier.graphicsLayer { rotationZ = turn }) { Glyph(G.Chevron, c.ink, 12.dp, 2.dp) }
                    }
                }
                if (tr.status == TrStatus.Failed) {
                    Box(
                        Modifier.squish(0.94f) { Translator.start(st, tab, target) }.height(40.dp).clip(RoundedCornerShape(20.dp))
                            .background(c.ink).padding(horizontal = 18.dp), contentAlignment = Alignment.Center
                    ) { T("Retry", 14.sp, 600, c.base) }
                } else Segment(tab, c)
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.squish(0.9f) { Translator.close() }.size(40.dp).clip(CircleShape).background(c.ink),
                    contentAlignment = Alignment.Center
                ) { Glyph(G.Close, c.base, 13.dp, 2.dp) }
            }
            // progress: a hairline that fills along the bottom of the bar, then fades away
            val p by animateFloatAsState(tr.progress, tween(350, easing = EaseOut), label = "trp")
            val show by animateFloatAsState(if (tr.status == TrStatus.Working) 1f else 0f, tween(400), label = "trs")
            Box(
                Modifier.align(Alignment.BottomStart).padding(horizontal = 22.dp).fillMaxWidth()
                    .height(2.dp).graphicsLayer { alpha = show }
            ) {
                Box(Modifier.fillMaxWidth().fillMaxHeight().clip(CircleShape).background(c.ink.copy(alpha = 0.12f)))
                Box(Modifier.fillMaxWidth(p.coerceIn(0.04f, 1f)).fillMaxHeight().clip(CircleShape).background(c.ink))
            }
        }
    }
}

/** Original | Translated, with a solid pill that slides to the chosen side. */
@Composable
private fun Segment(tab: Tab, c: Ink) {
    val tr = tab.tr
    val on = !tr.showOriginal && tr.status != TrStatus.Off
    val x by animateFloatAsState(if (on) 1f else 0f, spring(dampingRatio = 1f, stiffness = 700f), label = "seg")
    val w = 84.dp
    Box(Modifier.width(w * 2).height(40.dp).clip(RoundedCornerShape(20.dp)).background(c.ink.copy(alpha = 0.07f))) {
        Box(Modifier.offset(x = w * x).width(w).fillMaxHeight().padding(3.dp).clip(RoundedCornerShape(17.dp)).background(c.ink))
        Row(Modifier.fillMaxHeight()) {
            listOf("Original" to false, "Translated" to true).forEach { (label, value) ->
                val sel = value == on
                Box(
                    Modifier.width(w).fillMaxHeight().squish(0.95f) { Translator.showOriginal(tab, !value) },
                    contentAlignment = Alignment.Center
                ) { T(label, 13.sp, 600, if (sel) c.base else c.ink) }
            }
        }
    }
}

/** The language list that grows out of the bar: search, recent ones first, and "always translate". */
@Composable
private fun LangPicker(st: BrowserState, tab: Tab, c: Ink, target: String) {
    val ctx = LocalContext.current
    var q by remember { mutableStateOf("") }
    val recents = remember(target) { Translator.recents(ctx) }
    val src = tab.tr.source
    var always by remember(src) { mutableStateOf(src.isNotBlank() && src in Translator.always(ctx)) }
    val list = remember(q, recents) {
        val all = Langs.all.filter { q.isBlank() || it.english.contains(q, true) || it.native.contains(q, true) || it.code.startsWith(q, true) }
        if (q.isBlank()) recents.mapNotNull { Langs.of(it) } + all.filter { it.code !in recents }.sortedBy { it.english } else all
    }
    Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 10.dp)) {
        Row(Modifier.padding(horizontal = 12.dp).height(30.dp), verticalAlignment = Alignment.CenterVertically) {
            T("Translate to", 13.sp, 600, c.dim, Modifier.weight(1f))
        }
        Box(
            Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(23.dp)).background(c.ink.copy(alpha = 0.07f))
                .padding(horizontal = 18.dp), contentAlignment = Alignment.CenterStart
        ) {
            if (q.isEmpty()) T("Search languages", 15.sp, 500, c.dim)
            BasicTextField(
                q, { q = it }, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(fontFamily = Inter, fontWeight = FontWeight(500), fontSize = 15.sp, color = c.ink),
                cursorBrush = SolidColor(c.ink)
            )
        }
        Spacer(Modifier.height(6.dp))
        LazyColumn(Modifier.fillMaxWidth().height(260.dp)) {
            items(list, key = { it.code }) { l ->
                val sel = l.code == target
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 2.dp).height(50.dp).clip(RoundedCornerShape(22.dp))
                        .background(if (sel) c.ink else c.fill)
                        .squish(0.97f) {
                            Translator.picker = false
                            if (!sel || tab.tr.status == TrStatus.Off || tab.tr.status == TrStatus.Failed) Translator.start(st, tab, l.code)
                        }
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    T(l.native, 16.sp, 600, if (sel) c.base else c.ink, Modifier.weight(1f))
                    if (l.native != l.english) T(l.english, 13.sp, 500, if (sel) c.base.copy(alpha = 0.7f) else c.dim)
                }
            }
        }
        if (src.isNotBlank() && !Langs.same(src, target)) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 6.dp).height(50.dp).clip(RoundedCornerShape(22.dp))
                    .squish(0.97f) { always = !always; Translator.setAlways(ctx, src, always) }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                T("Always translate ${Langs.name(src)}", 15.sp, 500, c.ink, Modifier.weight(1f))
                MiniSwitch(always, c)
            }
        }
        if (tab.tr.status != TrStatus.Off) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp).height(46.dp).clip(RoundedCornerShape(22.dp))
                    .squish(0.97f) { Translator.stop(tab); Translator.close() }
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { T("Stop translating this tab", 15.sp, 500, c.dim) }
        }
    }
}

@Composable
private fun MiniSwitch(on: Boolean, c: Ink) {
    val p by animateFloatAsState(if (on) 1f else 0f, tween(220, easing = EaseOut), label = "sw")
    Box(Modifier.width(44.dp).height(26.dp).clip(CircleShape).background(if (on) c.ink else c.ink.copy(alpha = 0.18f))) {
        Box(Modifier.offset(x = 3.dp + 18.dp * p, y = 3.dp).size(20.dp).clip(CircleShape).background(c.base))
    }
}

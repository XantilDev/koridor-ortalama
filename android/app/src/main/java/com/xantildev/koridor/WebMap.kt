package com.xantildev.koridor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Google Play Hizmetleri olmayan cihazlarda (ör. BYD araç ekranı) Google haritası:
 * Maps JavaScript API bir WebView içinde. Panelin web anahtarı kullanılır; sayfa panel adresinden
 * yüklenmiş gibi açıldığı için anahtarın site kısıtı geçerlidir. Her açılış 1 harita yüklemesi sayılır.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
class WebMapHolder(ctx: Context) : LiveMapView {
    private val wv = WebView(ctx)
    override val view: android.view.View get() = wv
    override var onUserPan: () -> Unit = {}
    override var navMode = false
    override var rightInsetPx = 0
    override var onLongPress: (LatLng) -> Unit = {}
    private var pinAt: LatLng? = null
    override fun setPin(p: LatLng?) { pinAt = p; js(if (p == null) "setPin(null)" else "setPin([${p.lat},${p.lon}])") }

    private val main = Handler(Looper.getMainLooper())
    private val density = ctx.resources.displayMetrics.density
    private val heading = HeadingTracker("web")
    private var ready = false
    private var last: Triple<UiState, Int, Boolean>? = null

    // Çizilenlerin anahtarları (değişmeyeni tekrar göndermemek için)
    private var drawnRoute: Any? = null
    private var fittedTarget: Places.Place? = null
    private var corrKey = -1
    private var altsKey: Any? = null
    private var altIdx = -1
    private var trailSize = 0
    private var posKey = ""
    private var nightKey: Boolean? = null
    private var hadFix = false
    private var extrasKey: String? = null
    private var trafficOn: Boolean? = null

    inner class Bridge {
        @JavascriptInterface fun pan() { main.post { onUserPan() } }
        @JavascriptInterface fun alt(i: Int) { main.post { RouteSession.selectAlt(i) } }
        @JavascriptInterface fun ready() { main.post { ready = true; reset(); last?.let { (s, v, f) -> update(s, v, f) }; pinAt?.let { setPin(it) } } }
        @JavascriptInterface fun press(lat: Double, lon: Double) { main.post { onLongPress(LatLng(lat, lon)) } }
        @JavascriptInterface fun lost() { main.post { TLog.w("harita", "Web harita çizim bağlamı kayboldu, yeniden yükleniyor"); load() } }
        @JavascriptInterface fun fail() { main.post { TLog.e("harita", "Web harita yüklenemedi, OpenStreetMap'e geçiliyor"); MapChoice.webFailed = true } }
    }

    init {
        // Harita bütün alanı kaplasın (AndroidView içinde WebView kendi içeriği kadar kalmasın)
        wv.layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.webViewClient = object : WebViewClient() {
            // Arka planda haritanın çizim süreci kapatıldıysa uygulama çökmesin: harita baştan kurulur
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                main.post { TLog.w("harita", "Web harita çizim süreci kapandı (${if (detail?.didCrash() == true) "çöktü" else "sistem kapattı"}), yeniden kuruluyor"); MapChoice.webGen++ }
                return true
            }
        }
        wv.addJavascriptInterface(Bridge(), "Android")
        wv.setOnTouchListener { v, _ -> v.parent?.requestDisallowInterceptTouchEvent(true); false }
        load()
    }

    private fun load() {
        ready = false
        wv.loadDataWithBaseURL("https://personel.aysoftbilisim.com/arac-harita/", HTML.replace("__KEY__", KEY), "text/html", "utf-8", null)
    }

    /**
     * Arka plandan dönüş: harita sayfası duraklatılmış ya da çizim (WebGL) bağlamı kaybolmuş olabilir.
     * 45 sn'den uzun kaldıysa sayfa baştan yüklenir; kısa ise uyandırılıp her şey yeniden gönderilir,
     * 3 sn içinde cevap vermezse yine baştan yüklenir.
     */
    override fun foreground(awayMs: Long) {
        wv.onResume(); wv.resumeTimers()
        if (awayMs > 45_000 || !ready) { TLog.i("harita", "Web harita yeniden yüklendi (arka planda ${awayMs / 1000} sn${if (!ready) ", hazır değildi" else ""})"); load(); return }
        var answered = false
        wv.evaluateJavascript("(function(){try{google.maps.event.trigger(map,'resize');return 'ok'}catch(e){return 'err'}})()") { r ->
            answered = true
            if (r?.contains("ok") != true) load() else { reset(); last?.let { (s, v, f) -> update(s, v, f) } }
        }
        main.postDelayed({ if (!answered) { TLog.w("harita", "Web harita 3 sn cevap vermedi, yeniden yükleniyor"); load() } }, 3000)
    }

    private fun reset() {
        drawnRoute = null; corrKey = -1; altsKey = null; altIdx = -1; trailSize = 0; posKey = ""; nightKey = null; hadFix = false
        extrasKey = null; trafficOn = null
    }

    private fun js(code: String) { if (ready) wv.evaluateJavascript(code, null) }

    private fun pts(l: List<LatLng>): String {
        val sb = StringBuilder("[")
        l.forEachIndexed { i, p ->
            if (i > 0) sb.append(',')
            sb.append('[').append(String.format(java.util.Locale.US, "%.5f,%.5f", p.lat, p.lon)).append(']')
        }
        return sb.append(']').toString()
    }

    private fun q(t: String) = org.json.JSONObject.quote(t)

    override fun update(s: UiState, ver: Int, follow: Boolean) {
        last = Triple(s, ver, follow)
        if (!ready) return
        val n = AppSettings.isNight()
        if (n != nightKey) { nightKey = n; js("setNight($n)") }
        // Rota
        val ri = RouteSession.info
        if (ri !== drawnRoute) {
            drawnRoute = ri
            if (ri != null && ri.line.size >= 2) {
                val fit = fittedTarget != ri.target
                fittedTarget = ri.target
                js("setRoute(${pts(ri.line)},${pts(listOf(ri.start))},${pts(listOf(ri.target.ll))},$fit)")
            } else js("setRoute([],null,null,false)")
        }
        // Koridorlar (rotadakiler rotanın etrafında kırmızı kenar)
        val sim = s.mode == "sim"
        val ck = (ver * 2 + if (sim) 1 else 0) * 31 + System.identityHashCode(ri) + if (AppSettings.plainMap) 7 else 0
        if (ck != corrKey) {
            corrKey = ck
            val base = if (AppSettings.plainMap) emptyList() else if (ri != null) CorridorStore.all().filter { c ->
                ri.corridors.any { it.key == c.key } || (Geo.distToLine(c.from, ri.line) < 400 && Geo.distToLine(c.to, ri.line) < 400)
            } else CorridorStore.all()
            val list = base + if (sim && !AppSettings.plainMap) listOf(CorridorStore.withOverride(Engine.DEMO)) else emptyList()
            val sb = StringBuilder("[")
            list.forEachIndexed { i, c ->
                if (i > 0) sb.append(',')
                val sl = ri?.slice(c.from, c.to)
                sb.append("{\"f\":").append(pts(listOf(c.from)).removePrefix("[").removeSuffix("]"))
                if (sl != null) sb.append(",\"s\":").append(pts(sl)) else if (c.path.size >= 2) sb.append(",\"p\":").append(pts(c.path))
                sb.append(",\"t\":").append(q(c.name + " · " + (c.limit?.let { "limit $it" } ?: "limit ?"))).append('}')
            }
            js("setCorr(${sb.append(']')})")
        }
        // Rota seçenekleri
        val alts = RouteSession.shownAlts
        if (alts !== altsKey || RouteSession.altIndex != altIdx) {
            altsKey = alts; altIdx = RouteSession.altIndex
            val labels = alts.indices.joinToString(",") { i -> "{\"p\":${pts(listOf(alts[i].labelAt)).removePrefix("[").removeSuffix("]")},\"t\":${q(RouteSession.altLabel(i))}}" }
            js("setAlts([${alts.joinToString(",") { pts(it.line) }}],${RouteSession.altIndex},[$labels],${RouteSession.previewing})")
        }
        // Geçilen iz (yalnız yeni noktalar)
        val tr = s.track
        if (tr.size != trailSize) {
            if (tr.size < trailSize || trailSize == 0) js("setTrail(${pts(tr)},true)")
            else js("setTrail(${pts(tr.subList(trailSize, tr.size))},false)")
            trailSize = tr.size
        }
        // Trafik ve radar bölümleri
        val xk = MapExtras.key()
        if (xk != extrasKey) {
            extrasKey = xk
            js("setExtras([" + MapExtras.lines().joinToString(",") { l ->
                val rgb = String.format("#%06X", l.color and 0xFFFFFF)
                val a = ((l.color ushr 24) and 0xFF) / 255.0
                "{\"p\":${pts(l.pts)},\"c\":\"$rgb\",\"o\":${String.format(java.util.Locale.US, "%.2f", a)},\"w\":${l.widthDp},\"z\":${if (l.z < 1f) 8 else 12}}"
            } + "])")
            js("setPts([" + MapExtras.points().joinToString(",") { x ->
                "[${x.ll.lat},${x.ll.lon},${org.json.JSONObject.quote(x.icon)},${org.json.JSONObject.quote(x.title)}]"
            } + "])")
        }
        if (trafficOn != AppSettings.trafficLayer) { trafficOn = AppSettings.trafficLayer; js("setTraffic(${AppSettings.trafficLayer})") }
        // Konum ve kamera
        val p = s.pos
        if (p != null) {
            val h = heading.feed(p, s.speedKmh)
            val nav = navMode && AppSettings.headingUp && s.driving
            val inset = (rightInsetPx / density).toInt()
            val z = if (nav) NavZoom.of(s.speedKmh) else 17f
            val fol = follow && !RouteSession.previewing
            val key = "${p.lat},${p.lon},$h,$fol,$nav,$inset,$z"
            if (key != posKey) {
                posKey = key
                js("setPos(${p.lat},${p.lon},${h ?: "null"},$fol,$nav,$inset,${!hadFix && !RouteSession.previewing},$z,false,${s.speedKmh ?: 0})")
                hadFix = true
            }
        } else if (hadFix) { hadFix = false; js("clearPos()") }
    }

    override fun recenter(s: UiState) {
        val p = s.pos ?: return
        val nav = navMode && AppSettings.headingUp && s.driving
        NavZoom.bias = 0f
        val z = if (nav) NavZoom.of(s.speedKmh) else 17f
        posKey = ""
        js("setPos(${p.lat},${p.lon},${heading.deg ?: "null"},true,$nav,${(rightInsetPx / density).toInt()},false,$z,true)")
    }

    override fun zoomIn() { if (navMode) NavZoom.bias += 1f; js("map.setZoom(map.getZoom()+1)") }
    override fun zoomOut() { if (navMode) NavZoom.bias -= 1f; js("map.setZoom(map.getZoom()-1)") }
    override fun resume() { wv.onResume() }
    override fun pause() { wv.onPause() }

    companion object {
        /** Panelin web anahtarı (yalnız personel.aysoftbilisim.com sitesinden geçerli; zaten sitede açık). */
        const val KEY = "AIzaSyCkcKg0t29DyA8qblqUYCqSsPiIEe-soCk"

        private val HTML = """
<!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%;overflow:hidden;background:#e9e5dc}
#wrap{position:absolute;left:0;top:0;width:100%;height:100%}#map{width:100%;height:100%}
.night #map{filter:invert(.92) hue-rotate(180deg) brightness(.9)}</style></head>
<body><div id="wrap"><div id="map"></div></div>
<script>
var lp=null,pin=null;
function setPin(a){if(pin){pin.setMap(null);pin=null}if(a)pin=new google.maps.Marker({map:map,position:P(a),zIndex:30})}
var map,vec=false,objs={route:[],corr:[],alts:[]},trail=null,you=null,lastNav=false;
function gm_authFailure(){Android.fail()}
function P(a){return {lat:a[0],lng:a[1]}}
function clear(k){objs[k].forEach(function(o){o.setMap(null)});objs[k]=[]}
var lw=0,lh=0;
function size(){var w=document.documentElement.clientWidth,h=document.documentElement.clientHeight,el=document.getElementById('wrap');
 if(vec){el.style.cssText='position:absolute;left:0;top:0;width:100%;height:100%'}
 else{var d=Math.ceil(Math.sqrt(w*w+h*h));el.style.cssText='position:absolute;width:'+d+'px;height:'+d+'px;left:'+((w-d)/2)+'px;top:'+((h-d)/2)+'px;transform:'+(el.style.transform||'')}
 if(map&&(w!=lw||h!=lh)){lw=w;lh=h;google.maps.event.trigger(map,'resize')}}
setInterval(size,1000);
function dot(p,fill,stroke,r,z){return new google.maps.Marker({map:map,position:p,zIndex:z,clickable:false,
 icon:{path:google.maps.SymbolPath.CIRCLE,scale:r,fillColor:fill,fillOpacity:1,strokeColor:stroke,strokeWeight:3}})}
function init(){
 map=new google.maps.Map(document.getElementById('map'),{center:{lat:39,lng:35},zoom:6,mapId:'DEMO_MAP_ID',renderingType:'VECTOR',
  disableDefaultUI:true,clickableIcons:false,gestureHandling:'greedy',keyboardShortcuts:false});
 map.addListener('dragstart',function(){Android.pan();clearTimeout(lp)});
 // Uzun basma: dokunmada 'contextmenu' gelmeyebilir, basılı tutma süresiyle anlaşılır
 map.addListener('mousedown',function(e){clearTimeout(lp);var ll=e.latLng;lp=setTimeout(function(){Android.press(ll.lat(),ll.lng())},650)});
 map.addListener('mouseup',function(){clearTimeout(lp)});
 map.addListener('contextmenu',function(e){clearTimeout(lp);Android.press(e.latLng.lat(),e.latLng.lng())});
 map.addListener('heading_changed',function(){curH=map.getHeading()||0;if(you&&lastH!=null){iconH=null;setIconH(lastH)}});
 var done=false;function go(){if(done)return;done=true;vec=map.getRenderingType&&map.getRenderingType()==='VECTOR';size();
  google.maps.event.trigger(map,'resize');Android.ready()}
 map.addListener('renderingtype_changed',function(){if(map.getRenderingType()!=='UNINITIALIZED')go()});
 google.maps.event.addListenerOnce(map,'tilesloaded',go);setTimeout(go,4000);
 addEventListener('resize',size);size();
}
var tl=null;
function setTraffic(on){if(on&&!tl){tl=new google.maps.TrafficLayer();tl.setMap(map)}else if(!on&&tl){tl.setMap(null);tl=null}}
var xs=[];
function setExtras(list){xs.forEach(function(o){o.setMap(null)});xs=[];list.forEach(function(l){
 xs.push(new google.maps.Polyline({map:map,path:l.p.map(P),strokeColor:l.c,strokeOpacity:l.o,strokeWeight:l.w,zIndex:l.z,clickable:false}))})}
var ps=[];
function setPts(l){ps.forEach(function(o){o.setMap(null)});ps=[];l.forEach(function(q){
 ps.push(new google.maps.Marker({map:map,position:P([q[0],q[1]]),title:q[3],zIndex:25,label:{text:q[2],fontSize:'17px'},
  icon:{path:google.maps.SymbolPath.CIRCLE,scale:15,fillColor:'#fff',fillOpacity:1,strokeColor:'#DC2626',strokeWeight:3}}))})}
document.addEventListener('webglcontextlost',function(){Android.lost()},true);
function setNight(n){document.body.className=n?'night':''}
function setRoute(line,s,e,fit){clear('route');if(line.length<2)return;var r=line.map(P);
 objs.route.push(new google.maps.Polyline({map:map,path:r,strokeColor:'#0B57D0',strokeOpacity:.55,strokeWeight:10,zIndex:10}));
 objs.route.push(new google.maps.Polyline({map:map,path:r,strokeColor:'#4A8CFF',strokeOpacity:.65,strokeWeight:6,zIndex:11}));
 objs.route.push(dot(P(s[0]),'#2FBF71','#fff',7,15));objs.route.push(dot(P(e[0]),'#4DA3FF','#fff',8,15));
 if(fit){var b=new google.maps.LatLngBounds();r.forEach(function(p){b.extend(p)});map.fitBounds(b,60)}}
function setCorr(list){clear('corr');list.forEach(function(c){
 if(c.s)objs.corr.push(new google.maps.Polyline({map:map,path:c.s.map(P),strokeColor:'#E5322D',strokeWeight:17,zIndex:9}));
 else if(c.p)objs.corr.push(new google.maps.Polyline({map:map,path:c.p.map(P),strokeColor:'#D62B2B',strokeOpacity:.7,strokeWeight:5,zIndex:12}));
 var m=dot(P(c.f),'#ffffff','#D62B2B',5,13);m.setTitle(c.t);objs.corr.push(m)})}
var fitDone=null;
function lab(t,on){var w=t.length*9+28;var s='<svg xmlns="http://www.w3.org/2000/svg" width="'+w+'" height="36"><rect x="1" y="1" rx="12" width="'+(w-2)+'" height="34" fill="'+(on?'#1A73E8':'#FFFFFF')+'" stroke="'+(on?'#1A73E8':'#9AA4B2')+'" stroke-width="2"/><text x="13" y="24" font-family="sans-serif" font-weight="700" font-size="16" fill="'+(on?'#FFFFFF':'#111827')+'">'+t.replace(/&/g,'&amp;').replace(/</g,'&lt;')+'</text></svg>';
 return {url:'data:image/svg+xml;charset=UTF-8,'+encodeURIComponent(s),anchor:new google.maps.Point(w/2,36)}}
function setAlts(list,sel,labels,preview){clear('alts');list.forEach(function(l,i){if(i==sel)return;
 var pl=new google.maps.Polyline({map:map,path:l.map(P),strokeColor:'#8A96A3',strokeOpacity:.85,strokeWeight:8,zIndex:5});
 pl.addListener('click',function(){Android.alt(i)});objs.alts.push(pl)});
 (labels||[]).forEach(function(L,i){var mk=new google.maps.Marker({map:map,position:P(L.p),zIndex:25,icon:lab(L.t,i==sel)});
  mk.addListener('click',function(){Android.alt(i)});objs.alts.push(mk)});
 if(preview&&list.length&&fitDone!==list.length+':'+list[0].length){fitDone=list.length+':'+list[0].length;var b=new google.maps.LatLngBounds();
  list.forEach(function(l){l.forEach(function(a){b.extend(P(a))})});map.fitBounds(b,60);if(vec)map.moveCamera({heading:0,tilt:0})}}
function setTrail(pts,reset){if(!trail)trail=new google.maps.Polyline({map:map,path:[],strokeColor:'#F2B632',strokeOpacity:.6,strokeWeight:4,zIndex:14});
 var p=trail.getPath();if(reset)p.clear();pts.forEach(function(a){p.push(new google.maps.LatLng(a[0],a[1]))})}
function move(p,brg,d){var b=brg*Math.PI/180;return {lat:p.lat+d*Math.cos(b)/111320,lng:p.lng+d*Math.sin(b)/(111320*Math.cos(p.lat*Math.PI/180))}}
var curH=0,lastH=null;
function arrowRot(h){return vec?((h-curH)+360)%360:h}
function clearPos(){if(you){you.setMap(null);you=null}disp=null;anim=null}
// Yumuşak takip: yeni konum gelince ok ve harita önceki konumdan yenisine (iki konum arası süre kadar) kayarak gider,
// yön en kısa yoldan döner. Konum gecikirse ok son hızla en çok 1,5 sn tahmini ilerler (takılma hissi olmasın).
var disp=null,anim=null,raf=0,lastT=0,iconH=null,iconNull=null;
function lerpA(a,b,k){var d=((b-a+540)%360)-180;return (a+d*k+360)%360}
function setIconH(h){if(h==null){if(iconNull===true)return;iconNull=true;iconH=null;
  you.setIcon({path:google.maps.SymbolPath.CIRCLE,scale:8,fillColor:'#F2B632',fillOpacity:1,strokeColor:'#fff',strokeWeight:3});return}
 var r=arrowRot(h);if(iconNull===false&&iconH!=null&&Math.abs(((r-iconH+540)%360)-180)<0.5)return;iconNull=false;iconH=r;
 you.setIcon({path:google.maps.SymbolPath.FORWARD_CLOSED_ARROW,scale:6,rotation:r,fillColor:'#2F7BFF',fillOpacity:1,strokeColor:'#fff',strokeWeight:2})}
function render(lat,lon,h,o){var pos={lat:lat,lng:lon};lastH=h;
 if(!you){you=new google.maps.Marker({map:map,zIndex:20,clickable:false});iconH=null;iconNull=null}
 you.setPosition(pos);
 if(!o.follow&&!o.first){setIconH(h);if(!o.nav&&lastNav){lastNav=false}return}
 var z=(o.nav||o.first||o.force)?o.zz:Math.max(map.getZoom(),12);
 var hh=(o.nav&&h!=null)?h:0,mpp=156543.03*Math.cos(lat*Math.PI/180)/Math.pow(2,z);
 var c=move(pos,hh,(o.nav?innerHeight*0.25:0)*mpp);c=move(c,hh+90,(o.inset/2)*mpp);
 if(vec){map.moveCamera({center:c,zoom:z,heading:o.nav?hh:0,tilt:o.nav?45:0});curH=o.nav?hh:0}
 else{map.setCenter(c);if(map.getZoom()!=z)map.setZoom(z);document.getElementById('wrap').style.transform='rotate('+(o.nav?-hh:0)+'deg)'}
 setIconH(h);lastNav=o.nav}
function step(ts){raf=0;if(!anim)return;var a=anim,k=(ts-a.t0)/a.dur,lat,lon,h;
 if(k<1){var e=k;lat=a.f.lat+(a.t.lat-a.f.lat)*e;lon=a.f.lon+(a.t.lon-a.f.lon)*e;
   h=(a.t.h==null)?null:(a.f.h==null?a.t.h:lerpA(a.f.h,a.t.h,Math.min(1,k*1.5)))}
 else{var ex=Math.min(ts-a.t0-a.dur,1500);lat=a.t.lat;lon=a.t.lon;h=a.t.h;
   if(a.v>2.8&&h!=null&&ex>0){var q=move({lat:lat,lng:lon},h,a.v*ex/1000);lat=q.lat;lon=q.lng}}
 disp={lat:lat,lon:lon,h:h};render(lat,lon,h,a.o);
 if(k<1||(a.v>2.8&&ts-a.t0-a.dur<1500))raf=requestAnimationFrame(step)}
function setPos(lat,lon,h,follow,nav,inset,first,zz,force,kmh){
 var o={follow:follow,nav:nav,inset:inset,first:first,zz:zz,force:!!force},now=performance.now();
 var dt=lastT?now-lastT:1000;lastT=now;
 if(!disp||first||force||document.hidden||dt>5000){anim=null;if(raf){cancelAnimationFrame(raf);raf=0}disp={lat:lat,lon:lon,h:h};render(lat,lon,h,o);return}
 anim={f:{lat:disp.lat,lon:disp.lon,h:disp.h},t:{lat:lat,lon:lon,h:h},t0:now,dur:Math.max(300,Math.min(1500,dt)),o:o,v:(kmh||0)/3.6};
 if(!raf)raf=requestAnimationFrame(step)}
</script>
<script async src="https://maps.googleapis.com/maps/api/js?key=__KEY__&callback=init&v=weekly&language=tr&region=TR"></script>
</body></html>
"""
    }
}

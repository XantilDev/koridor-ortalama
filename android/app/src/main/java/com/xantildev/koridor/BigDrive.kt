package com.xantildev.koridor

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

private val BBg = Color(0xFF0D1214)
private val BPanel = Color(0xFF151C1F)
private val BLine = Color(0xFF25302F)
private val BFg = Color(0xFFE9EEEC)
private val BMuted = Color(0xFF8C9A97)
private val BRed = Color(0xFFD62B2B)
private val BOk = Color(0xFF2FBF71)
private val BWarn = Color(0xFFF2B632)
private val BOver = Color(0xFFFF5A4F)

private val BBlue = Color(0xFF4C8DFF)
private val BGlass = Color(0xF00D1214)

/**
 * Sürüş ekranı (dikey ve yatay): harita bütün ekranı kaplar, sağ kenarda ince bir bilgi paneli durur
 * (ortalama, limit, anlık hız, kalan). "Detay" ile panelin yanında tahmin ve ayrıntı kartı açılır.
 */
@Composable
fun BigDrive(s: UiState, onClose: () -> Unit) {
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val wide = cfg.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val ctx = LocalContext.current
    val voice = rememberVoice()
    val ver by CorridorStore.version.collectAsStateWithLifecycle()
    val c = s.corridor
    val inC = s.confirmed && c != null
    val lim = if (inC) c?.limit else null
    val avg = if (inC) s.avg else s.tripAvg
    val col = when {
        avg == null -> BMuted
        !inC || lim == null -> BOk
        avg > lim * 1.1 -> BOver   // %10'dan fazla: kırmızı
        avg > lim -> BWarn         // limit ile %10 arası: sarı (tolerans)
        else -> BOk
    }
    val route = RouteSession.info
    val pos = s.pos
    val remTot = if (route != null && pos != null) route.remainingFrom(pos) else route?.totalM
    val cruise = s.moveAvg?.takeIf { it > 20 } ?: route?.let { it.totalM / it.durationS * 3.6 } ?: 80.0
    // Ekran açıkken konum kapalıysa hazır durumda aç (araç hareket edince sürüş başlar)
    androidx.compose.runtime.LaunchedEffect(s.mode == "idle") {
        if (s.mode == "idle" && hasLocation(ctx) && locationOn(ctx) && !TrackingService.running) TrackingService.start(ctx, standby = true)
    }
    // Sıradaki EDS: rota varsa rotadakiler, yoksa gidiş yönündeki en yakın koridor
    val next = if (pos == null || inC) null else if (route != null) route.corridors
        .filter { Geo.dist(pos, it.from) > 50 }.minByOrNull { Geo.dist(pos, it.from) }
        ?.let { CorridorStore.withOverride(it) } else nextFree(s)
    var detail by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var settings by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (settings) QuickSettings(onClose = { settings = false }, onAll = { settings = false; onClose() })

    val screenW = cfg.screenWidthDp.dp
    val screenH = cfg.screenHeightDp.dp
    val target = when {
        !s.driving -> 0.dp
        wide -> (screenW * 0.2f).coerceIn(180.dp, 280.dp)
        else -> (screenW * 0.25f).coerceIn(96.dp, 140.dp)
    }
    val panelW by androidx.compose.animation.core.animateDpAsState(target, label = "panel")

    Box(Modifier.fillMaxSize().background(BBg)) {
        // ---- Harita: bütün ekran ----
        LiveMap(s, ver, controls = true, controlsLeft = true, nav = true, rightInset = panelW)

        // ---- Haritanın üstü (sol): yaklaşma, koridor durumu, rota seçenekleri ----
        val freeW = screenW - panelW - 28.dp
        if (s.driving) Column(
            Modifier.align(Alignment.TopStart).padding(10.dp).width(freeW.coerceAtLeast(120.dp)),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Directions.next?.let { NavBanner(it, wide) }
            // Haritanın üstündeki bilgi kutuları. Telefonda haritayı kapatmasın diye "Detay" altında toplanır;
            // EDS'ye ya da ileride işaretli radar/çevirme noktasına 2 km kala ve koridor girişinde kendiliğinden açılır.
            val chips = ArrayList<@Composable () -> Unit>()
            if (s.approachC != null) chips.add { ApproachBanner(s, big = wide) }
            else {
                val topChip = when {
                    inC -> "● Koridordasın · ${Geo.fmtKm(s.remaining)} kaldı" + if (s.partial) " · kısmi" else ""
                    c != null -> "● Koridor girişi · yön doğrulanıyor"
                    next != null && pos != null -> "Sıradaki EDS ${Geo.fmtKm(Geo.dist(pos, next.from))} · ${next.limit?.let { "limit $it" } ?: "limit ?"}"
                    else -> null
                }
                topChip?.let { t -> chips.add { MapChip(t, Modifier, if (inC || c != null) BWarn else BFg) } }
            }
            Traffic.ahead?.let { t -> chips.add { MapChip(t, Modifier, if (Traffic.aheadJam) BOver else BWarn) } }
            OurRadar.aheadText?.let { t -> chips.add { MapChip(t, Modifier, BOver) } }
            val rc = RadarMap.currentText
            if (rc != null) {
                chips.add { MapChip("🚓 $rc", Modifier, if (rc.startsWith("Bu bölümde uygulama yok")) BFg else BOver) }
                RadarMap.remainingText?.let { t -> chips.add { MapChip(t + (RadarMap.timeText()?.let { x -> " · $x" } ?: ""), Modifier, BWarn) } }
            } else (RadarMap.remainingNow ?: RouteSession.enforcement)?.let { e ->
                val r = e.radar; val o = e.other
                val t = RadarMap.timeText() ?: RouteSession.enforcementTime()
                if (r != null || o != null) chips.add {
                    MapChip("🚓 Kalan rotada " + listOfNotNull(r?.let { "$it radar" }, o?.let { "$it kontrol" }).joinToString(" · ") +
                        " noktası" + (t?.let { " · EGM $it" } ?: ""), Modifier, BOver)
                }
            }
            RadarMap.status?.let { t -> chips.add { MapChip(t, Modifier, BMuted) } }
            if (RouteSession.shownAlts.size > 1) chips.add { RouteChoices(compact = true) }

            if (wide) {
                MarkUndoChip()
                chips.forEach { it() }
            } else {
                var openManual by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
                // Elle açılan detay 20 sn sonra kendiliğinden kapanır (harita görünsün)
                androidx.compose.runtime.LaunchedEffect(openManual) { if (openManual) { kotlinx.coroutines.delay(20_000); openManual = false } }
                val auto = ((s.approachD ?: Double.MAX_VALUE) <= 2_000 && s.approachC != null) ||
                    (OurRadar.aheadM ?: Double.MAX_VALUE) <= 2_000 || (c != null && !inC)
                val open = openManual || auto
                MarkUndoChip()
                if (chips.isNotEmpty()) {
                    Text(
                        (if (open) "Detayı gizle ▴" else "Detay (${chips.size}) ▾"),
                        color = BFg, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(14.dp))
                            .clickable { openManual = !open }.padding(horizontal = 14.dp, vertical = 7.dp)
                    )
                    if (open) chips.forEach { it() }
                }
            }
        }
        if (s.driving && route != null && remTot != null && !detail) {
            val etaSec = route.etaS(remTot)   // Google'ın trafikli süresinden; 5 dk'da bir yenilenir
            val eta = clock(etaSec)
            Column(
                Modifier.align(Alignment.BottomStart).padding(10.dp).widthIn(max = freeW.coerceAtLeast(120.dp))
                    .clip(RoundedCornerShape(18.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(18.dp))
                    .clickable { detail = true }.padding(horizontal = 14.dp, vertical = 8.dp)
            ) {
                Text(etaText(etaSec),
                    color = BOk, fontSize = if (wide) 26.sp else 22.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("${Geo.fmtKm(remTot)} · varış $eta", color = BFg, fontSize = if (wide) 17.sp else 15.sp, maxLines = 1)
                Text(route.target.name, color = BMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        s.arrived?.let { MapChip("Hedefe vardın: $it", Modifier.align(Alignment.Center), BOk) }

        // ---- Sağ panel ----
        val panelMod = Modifier.align(Alignment.TopEnd).fillMaxHeight().width(panelW).padding(top = 8.dp, bottom = 8.dp, end = 8.dp)
            .clip(RoundedCornerShape(22.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(22.dp))
        if (!s.driving) {
            HomeOverlay(s, wide, next, voice, onClose) { settings = true }
            return@Box
        }
        SidePanel(s, inC, c, lim, avg, col, next, wide, panelW, voice, detail, { detail = !detail }, { settings = true }, panelMod)

        // ---- Detay kartı (panelin solunda) ----
        if (detail) {
            val dMod = if (wide) Modifier.align(Alignment.TopEnd).padding(top = 8.dp, bottom = 8.dp, end = panelW + 6.dp)
                .width((screenW * 0.42f).coerceIn(300.dp, 520.dp)).fillMaxHeight()
            else Modifier.align(Alignment.BottomStart).padding(start = 8.dp, bottom = 8.dp)
                .width(screenW - panelW - 14.dp).heightIn(max = screenH * 0.7f)
            DetailCard(s, inC, c, route, remTot, cruise, wide, onClose, { detail = false },
                dMod.clip(RoundedCornerShape(22.dp)).background(BGlass).border(1.dp, BBlue.copy(alpha = 0.5f), RoundedCornerShape(22.dp)))
        }
    }
}

/** Sağdaki ince panel: ortalama halkası, limit, anlık hız, kalan/pay, düğmeler. */
@Composable
private fun SidePanel(
    s: UiState, inC: Boolean, c: Corridor?, lim: Int?, avg: Double?, col: Color, next: Corridor?,
    wide: Boolean, panelW: androidx.compose.ui.unit.Dp, voice: () -> Unit, detail: Boolean, onDetail: () -> Unit, onSettings: () -> Unit, modifier: Modifier
) {
    val ctx = LocalContext.current
    val roomy = panelW >= 170.dp
    Column(
        modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (roomy) 10.dp else 8.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { GearButton(Modifier) { onSettings() } }
        Text(
            when {
                inC && s.partial -> "ORTALAMA\n(BURADAN)"
                inC -> "EDS\nORTALAMA"
                c != null -> "KORİDOR\nGİRİŞİ"
                else -> "GENEL\nORTALAMA"
            },
            color = if (inC) BWarn else BMuted, fontSize = if (roomy) 13.sp else 11.sp, lineHeight = if (roomy) 15.sp else 13.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.sp, textAlign = TextAlign.Center
        )
        // Ortalama halkası
        androidx.compose.foundation.layout.BoxWithConstraints(
            Modifier.fillMaxWidth(if (roomy) 0.86f else 1f).aspectRatio(1f).clip(CircleShape).background(BPanel)
                .border(if (roomy) 6.dp else 4.dp, if (avg == null) BLine else col, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            val big = with(androidx.compose.ui.platform.LocalDensity.current) { (maxWidth * 0.38f).toSp() }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(avg?.roundToInt()?.toString() ?: "—", color = if (avg == null) BMuted else if (inC) col else BFg,
                    fontSize = big, lineHeight = big, fontWeight = FontWeight.Bold, maxLines = 1)
                Text("km/s ort", color = BMuted, fontSize = if (roomy) 13.sp else 10.sp, maxLines = 1)
            }
        }
        // Şimdiki hızla koridor sonuna kadar gidilirse çıkıştaki ortalama
        val spNow = s.speedKmh
        if (inC && spNow != null && spNow >= 10 && s.elapsed > 30 && s.remaining > 50) {
            val proj = (s.traveled + s.remaining) / (s.elapsed + s.remaining / (spNow / 3.6)) * 3.6
            val pc = if (lim != null && proj > lim * 1.1) BOver else if (lim != null && proj > lim) BWarn else BOk
            Text("Bu hızla bitiş: ${proj.roundToInt()}", color = pc, fontSize = if (roomy) 15.sp else 12.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 2, modifier = Modifier.fillMaxWidth())
        }
        if (inC) LinearProgressIndicator(
            progress = { s.progress },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
            color = BWarn, trackColor = BLine
        )
        // Anlık hız + limit
        val sp = s.speedKmh
        val signSize = if (roomy) 76 else 62
        // Koridordayken levhaya dokununca "Levhada ne yazıyor?" (EGM limiti yanlış olabiliyor)
        var limDlg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
        val onSign: (() -> Unit)? = if (inC && c != null) ({ limDlg = true }) else null
        if (roomy) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            SpeedBox(sp, lim, roomy, Modifier.weight(1f)); LimitSign(s, lim, signSize, roomy, onSign)
        } else { SpeedBox(sp, lim, roomy, Modifier.fillMaxWidth()); LimitSign(s, lim, signSize, roomy, onSign) }
        if (inC) SharedLimit.label(c)?.let { Text(it, color = BMuted, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 2) }
        if (limDlg && c != null) LimitDialog(c, onDismiss = { limDlg = false }) { v -> Engine.setLimit(c, v); limDlg = false }
        // Kalan / pay ya da sıradaki
        if (inC) {
            PanelLine("KALAN", Geo.fmtKm(s.remaining), null, roomy)
            PanelLine("PAY", s.slack?.let { Geo.fmtSlack(it) } ?: "—", s.slack?.let { if (it >= 0) BOk else BOver }, roomy)
        } else {
            val pos = s.pos
            if (next != null && pos != null) PanelLine("SIRADAKİ", Geo.fmtKm(Geo.dist(pos, next.from)), BWarn, roomy)
            PanelLine("YOL", Geo.fmtKm(s.trip.dist), null, roomy)
        }
        (s.arrived?.let { "Hedefe vardın" } ?: s.note)?.let {
            Text(it, color = BWarn, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.height(2.dp))
        // Düğmeler
        val bh = if (roomy) 52.dp else 46.dp
        val fs = if (roomy) 17.sp else 14.sp
        Button(onClick = onDetail, modifier = Modifier.fillMaxWidth().height(bh), contentPadding = PaddingValues(4.dp),
            colors = ButtonDefaults.buttonColors(containerColor = if (detail) BBlue else BPanel, contentColor = BFg)) {
            Text(if (detail) "Kapat ›" else "‹ Detay", fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        Button(onClick = voice, modifier = Modifier.fillMaxWidth().height(bh), contentPadding = PaddingValues(4.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BPanel, contentColor = BFg)) {
            Text(if (roomy) "🎤 Konuş" else "🎤", fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        if (OurRadar.enabled) {
            var marking by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<LatLng?>(null) }
            Button(onClick = { marking = s.pos ?: LatLng(0.0, 0.0) }, modifier = Modifier.fillMaxWidth().height(bh), contentPadding = PaddingValues(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D), contentColor = Color.White)) {
                Text(if (roomy) "🚓 İşaretle" else "🚓", fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
            }
            marking?.let { at -> MarkDialog(at.takeIf { it.lat != 0.0 }) { marking = null } }
        }
        Button(onClick = { TrackingService.end(ctx) }, modifier = Modifier.fillMaxWidth().height(bh), contentPadding = PaddingValues(4.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BOver, contentColor = Color.White)) {
            Text(if (roomy) "Sürüşü bitir" else "Bitir", fontSize = fs, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun LimitSign(s: UiState, lim: Int?, signSize: Int, roomy: Boolean, onClick: (() -> Unit)? = null) {
    if (lim == null && s.roadLimit != null && onClick == null) RoadLimitSign(s, signSize) else Box(
        Modifier.size(signSize.dp).clip(CircleShape).then(if (onClick != null) Modifier.clickable { onClick() } else Modifier)
            .background(if (lim != null) Color.White else BPanel)
            .border(if (roomy) 9.dp else 7.dp, if (lim != null) BRed else BLine, CircleShape),
        contentAlignment = Alignment.Center
    ) { Text(lim?.toString() ?: "—", color = if (lim != null) Color(0xFF111111) else BMuted, fontSize = if (roomy) 28.sp else 22.sp, fontWeight = FontWeight.Bold) }
}

@Composable
private fun SpeedBox(sp: Int?, lim: Int?, roomy: Boolean, m: Modifier) {
    Column(m.clip(RoundedCornerShape(14.dp)).background(BPanel).border(1.dp, BLine, RoundedCornerShape(14.dp)).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text("ANLIK", color = BMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        Text(sp?.toString() ?: "—", fontSize = if (roomy) 34.sp else 28.sp, lineHeight = if (roomy) 36.sp else 30.sp, fontWeight = FontWeight.Bold,
            color = if (sp != null && lim != null && sp > lim * 1.1) BOver else if (sp != null && lim != null && sp > lim) BWarn else BFg, maxLines = 1)
    }
}

private fun etaText(sec: Double): String {
    val m = (sec / 60).roundToInt()
    return if (m >= 60) "${m / 60} sa ${m % 60} dk" else "$m dk"
}

/** Google Haritalar gibi yeşil yönlendirme kutusu: ok, mesafe, talimat; yakın ikinci manevra altta. */
@Composable
private fun NavBanner(n: Directions.Next, wide: Boolean) {
    val green = Color(0xFF0F6B3E)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(green)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(Directions.arrow(n.step.code), color = Color.White, fontSize = if (wide) 54.sp else 44.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(end = 10.dp))
            Column(Modifier.weight(1f)) {
                Text(Directions.distText(n.distM), color = Color.White, fontSize = if (wide) 30.sp else 26.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Text(n.step.text, color = Color.White, fontSize = if (wide) 19.sp else 16.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        val a = n.after
        if (a != null && n.afterGapM != null && n.afterGapM < 300 && a.code != "straight") {
            Text("Sonra  ${Directions.arrow(a.code)}  ${a.text}", color = Color.White, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().background(Color(0xFF0A4F2D)).padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun GearButton(modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.size(46.dp).clip(CircleShape).background(BPanel).border(1.dp, BLine, CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { Text("⚙", color = BFg, fontSize = 24.sp) }
}

@Composable
private fun PanelLine(k: String, v: String, color: Color?, roomy: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(k, color = BMuted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, maxLines = 1)
        Text(v, color = color ?: BFg, fontSize = if (roomy) 24.sp else 18.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** Detay kartı: koridor/yolculuk ayrıntısı, tahmini ortalama, rota, uygulamaya dönüş. */
@Composable
private fun DetailCard(
    s: UiState, inC: Boolean, c: Corridor?, route: RouteSession.Info?, remTot: Double?, cruise: Double,
    wide: Boolean, onApp: () -> Unit, onHide: () -> Unit, modifier: Modifier
) {
    Column(
        modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    when { c != null -> c.name; s.driving -> "Serbest sürüş"; else -> "Sürüş başlamadı" },
                    color = BFg, fontSize = 19.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (inC && c != null) "Ortalama hız koridoru · ${Geo.fmtKm(c.lengthM)}" + (if (s.partial) " · kısmi ölçüm" else "")
                    else "Koridor dışında · genel ortalaman gösteriliyor",
                    color = BMuted, fontSize = 13.sp, maxLines = 2
                )
            }
            Text("✕", color = BFg, fontSize = 22.sp, modifier = Modifier.clip(CircleShape).clickable { onHide() }.padding(10.dp))
        }
        if (Firma.enabled) TripTypeChip()
        RadarSegList()
        DiagBox()
        val enf = RouteSession.enforcement
        val ctx = LocalContext.current
        when {
            enf?.text != null -> Text("🚓 ${enf.text} Yerleri EGM tarafından açıklanmıyor.", color = BWarn, fontSize = 14.sp)
            TrafikApi.lastRaw != null -> {
                Text("🚓 Radar/kontrol sayısı EGM yanıtından okunamadı. Aşağıdaki düğmeyle yanıtı gönderirsen okunacak şekilde düzeltilir.", color = BMuted, fontSize = 13.sp)
                androidx.compose.material3.OutlinedButton(onClick = {
                    val i = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain").putExtra(android.content.Intent.EXTRA_TEXT, TrafikApi.lastRaw)
                    ctx.startActivity(android.content.Intent.createChooser(i, "EGM rota yanıtını paylaş"))
                }) { Text("EGM rota yanıtını paylaş", color = BFg) }
            }
        }
        val tiles = if (inC) listOf(
            Triple("KALAN", Geo.fmtKm(s.remaining), null),
            Triple("ZAMAN PAYI", s.slack?.let { Geo.fmtSlack(it) } ?: "—", s.slack?.let { if (it >= 0) BOk else BOver }),
            Triple("EN FAZLA ORT.", s.maxAvgLeft, null),
            Triple("EDS İÇİ BEKLEME", Geo.fmtT(s.corridorStop), if (s.corridorStop > 0) BWarn else null)
        ) else listOf(
            Triple("MESAFE", Geo.fmtKm(s.trip.dist), null),
            Triple("SÜRE", Geo.fmtT(s.trip.time), null),
            Triple("HAREKET ORT.", s.moveAvg?.let { "${it.roundToInt()} km/s" } ?: "—", null),
            Triple("BEKLEME", Geo.fmtT(s.trip.stop), null)
        )
        tiles.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { (k, v, cl) -> WideTile(k, v, cl, Modifier.weight(1f)) }
            }
        }
        Estimate(s, inC, c, remTot, cruise, false, Modifier.fillMaxWidth())
        if (route != null && remTot != null) {
            Text("Hedef: ${route.target.name} · kalan ${Geo.fmtKm(remTot)} · rotada ${route.corridors.size} koridor",
                color = BFg, fontSize = 14.sp)
        }
        Button(onClick = onApp, modifier = Modifier.fillMaxWidth().height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = BPanel, contentColor = BFg)) {
            Text("Uygulama ekranı (yolculuklar, garaj, ayarlar)", fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private fun clock(secFromNow: Double): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr", "TR"))
        .format(java.util.Date(System.currentTimeMillis() + (secFromNow * 1000).toLong()))

private fun dur(sec: Double): String {
    val m = (sec / 60).toInt()
    return if (m >= 60) "${m / 60} sa ${m % 60} dk" else "$m dk ${(sec % 60).roundToInt()} sn"
}

/**
 * Çubukla hız seç: koridordaysa koridor sonu ortalaması, çıkış süresi ve varış;
 * koridor dışındaysa varış saati ve yolculuk ortalaması tahmini. Çubuk en fazla limit +%10.
 */
@Composable
private fun Estimate(s: UiState, inC: Boolean, c: Corridor?, remTot: Double?, cruise: Double, compact: Boolean, modifier: Modifier) {
    val lim = if (inC) c?.limit else null
    val maxV = if (lim != null) kotlin.math.floor(lim * 1.1).toInt() else 140
    val minV = 40
    var v by androidx.compose.runtime.saveable.rememberSaveable(c?.key ?: "serbest") {
        androidx.compose.runtime.mutableFloatStateOf((lim ?: cruise.roundToInt().coerceIn(minV, maxV)).toFloat())
    }
    val vi = v.roundToInt().coerceIn(minV, maxV)
    Column(
        modifier.clip(RoundedCornerShape(20.dp)).background(BPanel).border(1.dp, BBlue.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (!compact) Text("TAHMİNİ ORTALAMA", color = BBlue, fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
        if (inC && lim == null) {
            Text("Bu koridorun limiti bilinmiyor. “Ayrıntılar”dan tabelaya dokunup levhadaki limiti girersen tahmin burada çıkar.", color = BFg, fontSize = 15.sp)
            return@Column
        }
        if (!inC && remTot == null) {
            Text("Hedef seçilmedi. Varış tahmini için “Konuş”a basıp gideceğin yeri söyle ya da “Nereye?”den seç.", color = BFg, fontSize = 15.sp)
            return@Column
        }
        Row(verticalAlignment = Alignment.Bottom) {
            if (compact) Text("TAHMİN  ", color = BBlue, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(if (inC) "Kalan ${Geo.fmtKm(s.remaining)}'yi " else "Kalan ${remTot?.let { Geo.fmtKm(it) } ?: "yolu"} ", color = BMuted, fontSize = 16.sp)
            Text("$vi km/s", color = if (lim != null && vi > lim) BWarn else BFg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(" ile gidersem", color = BMuted, fontSize = 16.sp)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$minV", color = BMuted, fontSize = 13.sp)
            androidx.compose.material3.Slider(
                value = v, onValueChange = { v = it }, valueRange = minV.toFloat()..maxV.toFloat(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = BBlue, inactiveTrackColor = BLine)
            )
            Text(if (lim != null) "$maxV\nlimit +%10" else "$maxV", color = BMuted, fontSize = 12.sp, lineHeight = 14.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (inC && lim != null) {
                val tRem = s.remaining / (vi / 3.6)
                val fin = (s.traveled + s.remaining) / (s.elapsed + tRem) * 3.6
                val fc = when { fin > lim * 1.1 -> BOver; fin > lim -> BWarn; else -> BOk }
                ResBox("KORİDOR SONU ORT.", "${fin.roundToInt()} km/s", fc, Modifier.weight(1f))
                ResBox("KORİDORDAN ÇIKIŞ", dur(tRem), null, Modifier.weight(1f))
                val after = if (remTot != null) (remTot - s.remaining).coerceAtLeast(0.0) / (cruise / 3.6) else null
                ResBox("HEDEFE VARIŞ", if (after != null) clock(tRem + after) else "—", null, Modifier.weight(1f))
            } else if (remTot != null) {
                val tRem = remTot / (vi / 3.6)
                val tripAvg = (s.trip.dist + remTot) / (s.trip.time + tRem).coerceAtLeast(1.0) * 3.6
                ResBox("HEDEFE VARIŞ", clock(tRem), null, Modifier.weight(1f))
                ResBox("KALAN SÜRE", dur(tRem), null, Modifier.weight(1f))
                ResBox("YOLCULUK ORT.", "${tripAvg.roundToInt()} km/s", null, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun ResBox(k: String, v: String, color: Color?, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).background(BBg).border(1.dp, BLine, RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        Text(k, color = BMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(v, color = color ?: BFg, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun WideTile(k: String, v: String, color: Color?, modifier: Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(BPanel).border(1.dp, BLine, RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 8.dp)) {
        Text(k, color = BMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(v, color = color ?: BFg, fontSize = 28.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun MapChip(text: String, modifier: Modifier, color: Color) {
    Text(
        text, color = color, fontSize = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clip(RoundedCornerShape(14.dp)).background(Color(0xE60D1214)).border(1.dp, BLine, RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp)
    )
}

// ---------------- Ana ekran (sürüş yokken): harita, arama çubuğu, kısayollar, rota önizleme ----------------

private fun bearingDeg(a: LatLng, b: LatLng): Double {
    val la1 = Math.toRadians(a.lat); val la2 = Math.toRadians(b.lat)
    val dl = Math.toRadians(b.lon - a.lon)
    val y = Math.sin(dl) * Math.cos(la2)
    val x = Math.cos(la1) * Math.sin(la2) - Math.sin(la1) * Math.cos(la2) * Math.cos(dl)
    return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360
}

/** Hedefsiz sürüşte gidiş yönündeki (±45°) en yakın EDS girişi (30 km içinde). */
private fun nextFree(s: UiState): Corridor? {
    val p = s.pos ?: return null
    val back = s.track.asReversed().firstOrNull { Geo.dist(it, p) > 40 } ?: return null
    val h = bearingDeg(back, p)
    return CorridorStore.all().asSequence()
        .filter { Geo.dist(p, it.from) in 50.0..30_000.0 }
        .filter { var d = Math.abs(bearingDeg(p, it.from) - h); if (d > 180) d = 360 - d; d < 45 }
        .minByOrNull { Geo.dist(p, it.from) }
        ?.let { CorridorStore.withOverride(it) }
}

@Composable
private fun RoundIcon(text: String, label: String, onClick: () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Text(text, color = BFg, fontSize = 22.sp, modifier = Modifier.semantics { contentDescription = label })
    }
}

@Composable
private fun PlaceChip(text: String, color: Color = BFg, onClick: () -> Unit) {
    Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1,
        modifier = Modifier.clip(RoundedCornerShape(99.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(99.dp))
            .clickable { onClick() }.padding(horizontal = 16.dp, vertical = 11.dp))
}

@Composable
private fun HomeOverlay(s: UiState, wide: Boolean, next: Corridor?, voice: () -> Unit, onApp: () -> Unit, onSettings: () -> Unit) {
    val ctx = LocalContext.current
    val rs = RouteSession
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    var searching by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var charging by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if (searching) SearchDialog { searching = false }
    if (charging) ChargingDialog(s) { charging = false }
    val home = Places.loadSlot(ctx, "ev")
    val work = Places.loadSlot(ctx, "is")
    val saved = Places.savedList(ctx)
    val colW = if (wide) (cfg.screenWidthDp.dp * 0.44f).coerceIn(340.dp, 540.dp) else cfg.screenWidthDp.dp
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopStart).width(colW).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Arama çubuğu
            Row(
                Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(29.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(29.dp)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundIcon("⚙", "Ayarlar", onSettings)
                Text("Nereye gidiyorsun?", color = BMuted, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    modifier = Modifier.weight(1f).fillMaxHeight().clickable { searching = true }.wrapContentHeight())
                RoundIcon("🎤", "Konuş", voice)
            }
            // Kısayollar: Ev, İş, kayıtlı yerler, şarj
            Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaceChip("🏠 Ev") { if (home != null) rs.go(ctx, home) else { Nav.big = false; Nav.tab = 1 } }
                PlaceChip("🏢 İş") { if (work != null) rs.go(ctx, work) else { Nav.big = false; Nav.tab = 1 } }
                PlaceChip("⚡ Şarj", BOk) { charging = true }
                saved.forEach { p -> PlaceChip("📍 " + p.name) { rs.go(ctx, p) } }
            }
            if (Firma.enabled) TripTypeChip()
            MuayeneChip()
        }
        // Alt kart: rota önizleme ya da hazır durumu
        Column(
            Modifier.align(Alignment.BottomStart).width(colW).padding(10.dp)
                .clip(RoundedCornerShape(22.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(22.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val info = rs.info
            if (rs.busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = BBlue, trackColor = BLine)
            if (rs.previewing && info != null && !rs.busy) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(info.target.name, color = BFg, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${etaText(info.durationS)} · ${Geo.fmtKm(info.totalM)} · " +
                            (if (info.corridors.isEmpty()) "EDS yok" else "${info.corridors.size} EDS"),
                            color = BMuted, fontSize = 15.sp, maxLines = 1)
                        Text("Başlangıç: ${info.startLabel}" + (Places.lastFixSource?.let { " · $it" } ?: ""),
                            color = BMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        // Kayıtlı Ev/İş adresi aramada başka şehirdeki aynı isimli yere eşleşmiş olabilir
                        val slot = when (info.target) { home -> "Ev"; work -> "İş"; else -> null }
                        val far = Geo.dist(info.start, info.target.ll)
                        if (slot != null && far > 150_000) Text(
                            "⚠ Kayıtlı $slot adresi buraya ${(far / 1000).toInt()} km uzakta; yanlış yere kaydedilmiş olabilir. " +
                                "Haritada doğru yere uzun basıp “${if (slot == "Ev") "🏠 Ev yap" else "💼 İş yap"}” ile düzelt.",
                            color = BOver, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    RoundIcon("✕", "Vazgeç") { rs.clear() }
                }
                rs.enforcement?.text?.let { Text("🚓 $it", color = BOver, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                RadarSegList()
                RouteChoices(compact = true)
                Button(onClick = { rs.startNav(ctx) }, modifier = Modifier.fillMaxWidth().height(60.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BOk, contentColor = Color(0xFF06140C))) {
                    Text("▶  Başlat", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            } else {
                (rs.retryText ?: rs.msg)?.let {
                    Text(it, color = if (rs.msgBad) BOver else BWarn, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(if (s.mode == "bekle") "Hazır" else "Konum kapalı", color = if (s.mode == "bekle") BOk else BMuted,
                            fontSize = 20.sp, fontWeight = FontWeight.Bold)
                        Text(if (s.mode == "bekle") "Hareket edince sürüş kendiliğinden başlar" else "Konumu açınca hazır olur",
                            color = BFg, fontSize = 14.sp, maxLines = 2)
                        val pos = s.pos
                        if (next != null && pos != null) Text("Sıradaki EDS ${Geo.fmtKm(Geo.dist(pos, next.from))}", color = BWarn, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text(s.speedKmh?.toString() ?: "—", color = BFg, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                    Text(" km/s", color = BMuted, fontSize = 13.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.OutlinedButton(onClick = onApp, modifier = Modifier.weight(1f).height(52.dp)) {
                        Text("Yolculuklar · Ayarlar", color = BFg, fontSize = 15.sp, maxLines = 1)
                    }
                    Button(onClick = { if (hasLocation(ctx)) TrackingService.start(ctx) }, modifier = Modifier.weight(1f).height(52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = BPanel, contentColor = BFg)) {
                        Text("Sürüşü başlat", fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** Arama: yazınca Google/OSM sonuçları; boşken kayıtlı yerler. Seçince rota önizlenir. */
@Composable
private fun SearchDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val rs = RouteSession
    val voice = rememberVoice()
    val focus = androidx.compose.runtime.remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(BBg).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RoundIcon("←", "Geri", onClose)
                androidx.compose.material3.OutlinedTextField(
                    value = rs.query, onValueChange = { rs.type(ctx, it) }, singleLine = true,
                    placeholder = { Text("Adres, firma ya da yer") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { rs.search(ctx) }),
                    modifier = Modifier.weight(1f).focusRequester(focus)
                )
                RoundIcon("🎤", "Konuş") { onClose(); voice() }
            }
            Button(onClick = { rs.search(ctx) }, enabled = rs.query.isNotBlank() && !rs.busy, modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text(if (rs.busy) "Aranıyor…" else "Ara", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            }
            rs.msg?.let { Text(it, color = if (rs.msgBad) BOver else BMuted, fontSize = 14.sp) }
            val sug = if (rs.results.isEmpty()) rs.suggestions else emptyList()
            if (sug.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                sug.forEach { g ->
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(BPanel).border(1.dp, BLine, RoundedCornerShape(12.dp))
                            .clickable { onClose(); rs.pick(ctx, g) }.padding(horizontal = 14.dp, vertical = 10.dp)
                    ) {
                        Text((if (g.place != null) "⭐ " else "📍 ") + g.title, color = BFg, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (g.sub.isNotBlank()) Text(g.sub, color = BMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            val list = if (rs.results.isNotEmpty()) rs.results else if (sug.isNotEmpty()) emptyList() else Places.savedList(ctx)
            if (rs.results.isEmpty() && list.isNotEmpty()) Text("Kayıtlı yerler", color = BMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            androidx.compose.foundation.lazy.LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(list.size) { i ->
                    val p = list[i]
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(BPanel).border(1.dp, BLine, RoundedCornerShape(14.dp))
                            .clickable { onClose(); rs.go(ctx, p) }.padding(14.dp)
                    ) {
                        Text("📍 " + p.name, color = BFg, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (p.detail.isNotBlank()) Text(p.detail, color = BMuted, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** Şarj istasyonları: rota varsa yol boyunca, yoksa yakında. Dokununca oraya rota. */
@Composable
private fun ChargingDialog(s: UiState, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var list by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<List<Places.Place>?>(null) }
    var err by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    val here = s.pos ?: Places.currentLocation(ctx)
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (here == null) { err = "Konum yok. Konum açılınca tekrar dene."; return@LaunchedEffect }
        list = try { Places.charging(here, RouteSession.info?.line) } catch (e: Exception) { err = "Arama yapılamadı: ${e.message}"; emptyList() }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (RouteSession.info != null) "⚡ Rota üzerindeki şarj istasyonları" else "⚡ Yakındaki şarj istasyonları") },
        text = {
            Column(Modifier.heightIn(max = 460.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                err?.let { Text(it) }
                val l = list
                if (l == null && err == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (l != null && l.isEmpty() && err == null) Text("Yakında şarj istasyonu bulunamadı.")
                l?.forEach { p ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onClose(); RouteSession.go(ctx, p) }.padding(vertical = 8.dp)) {
                        Text(p.name, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(here?.let { Geo.fmtKm(Geo.dist(it, p.ll)) }, p.detail.ifBlank { null }).joinToString(" · "),
                            fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onClose) { Text("Kapat") } }
    )
}

/** Şirket aracının muayenesi 30 günden az kaldıysa uyarı (panelden girilen tarih). */
@Composable
fun MuayeneChip() {
    val ctx = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(VehicleStore.activeId, Firma.accounts.size) { Firma.checkMuayene() }
    val g = Firma.muayeneGun ?: return
    if (g > 30) return
    val red = g <= 7
    Text(
        "🗓 " + when { g < 0 -> "Muayene ${-g} gün geçti!"; g == 0 -> "Muayene bugün!"; else -> "Muayeneye $g gün kaldı" } +
            " · ${VehicleStore.active.plate}",
        color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(if (red) Color(0xFFDC2626) else Color(0xFFC2410C))
            .padding(horizontal = 14.dp, vertical = 9.dp)
    )
}

/** EGM radar/kontrol sayıları ilçe arası bölümlere göre (fark yöntemi). Yerler kesin değil, bölüm bölüm. */
@Composable
fun RadarSegList() {
    val inf = RouteSession.info ?: return
    val list = RadarMap.segs.filter { it.info.target == inf.target }
    val asking = RadarMap.status?.takeIf { it.startsWith("EGM bölümleri soruluyor") }
    if (list.isEmpty() && asking == null) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("🚓 İlçe arası radar/kontrol (EGM · ${RadarMap.timeText() ?: ""})", color = BMuted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        Text(RadarMap.sourceNote, color = BMuted, fontSize = 12.sp, lineHeight = 15.sp)
        asking?.let { Text("⏳ $it", color = BWarn, fontSize = 13.sp) }
        list.forEach { g ->
            val any = g.radar > 0 || g.other > 0
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${g.fromName} – ${g.toName}", color = BFg, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(when {
                        g.unknown -> "hesaplanamadı"
                        any -> listOfNotNull(g.radar.takeIf { it > 0 }?.let { "$it radar" }, g.other.takeIf { it > 0 }?.let { "$it kontrol" }).joinToString(" · ")
                        else -> "yok"
                    },
                    color = if (g.unknown) BMuted else if (any) BOver else BOk, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                val ours = OurRadar.inSegment(inf, inf.project(g.info.pointAt(g.startAlong)).first, inf.project(g.info.pointAt(g.endAlong)).first)
                if (ours > 0) Text(" · bizde $ours nokta", color = BWarn, fontSize = 13.sp, maxLines = 1)
            }
        }
    }
}

/** 🔧 Teşhis: rota kaynağı, trafik verisi ve EGM sorgularının durumu (sorun olunca nedenini görmek için). */
@Composable
fun DiagBox() {
    val inf = RouteSession.info
    var sendMsg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    var sending by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(BPanel).border(1.dp, BLine, RoundedCornerShape(12.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text("🔧 Teşhis", color = BFg, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        if (inf == null) Text("Rota yok.", color = BMuted, fontSize = 12.sp)
        else {
            val tr = Traffic.of(inf.line)
            Text("Rota: ${RouteSession.routeSource ?: "—"}", color = BMuted, fontSize = 12.sp)
            Text("Başlangıç: ${inf.startLabel} · ${Places.lastFixSource ?: "—"}", color = BMuted, fontSize = 12.sp)
            Text("Trafik: " + (if (tr.isEmpty()) "yavaş/sıkışık bölüm yok" else "${tr.count { it.level == 1 }} yavaş, ${tr.count { it.level >= 2 }} sıkışık bölüm") +
                (GoogleApi.trafficError?.let { " · trafikli istek hatası: $it" } ?: ""), color = BMuted, fontSize = 12.sp)
            Text("EGM: " + RadarMap.diag() + (TrafikApi.lastMethod?.let { " · yöntem: $it" } ?: ""), color = if (RadarMap.lastError != null) BWarn else BMuted, fontSize = 12.sp)
        }
        Text("İlçe listesi: ${DistrictFinder.source}", color = BMuted, fontSize = 12.sp)
        Access.notice?.let { Text(it, color = BWarn, fontSize = 12.sp) }
        Access.quotaText?.let {
            val who = when (Access.type) {
                "kod" -> "Misafir" + (Access.guestName?.let { n -> ": $n" } ?: "")
                "firma" -> "Firma cihazı" + (Access.guestName?.let { n -> ": $n" } ?: "")
                "calisan" -> "Çalışan"
                else -> "Kodsuz"
            }
            Text("$who · $it", color = BMuted, fontSize = 12.sp)
        }
        if (Access.freeMode) {
            var codeDlg by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
            OutlinedButton(onClick = { codeDlg = true }, modifier = Modifier.fillMaxWidth()) { Text("🔑 Davet kodu gir", color = BFg) }
            if (codeDlg) AccessCodeDialog { codeDlg = false }
        }
        if (MapDiag.text.isNotBlank()) Text(MapDiag.text, color = BMuted, fontSize = 12.sp)
        if (Firma.enabled) {
            Text("Kayıtlar: " + (if (!AppSettings.techLog) "kapalı (Ayarlar)" else
                "bekleyen ${TLog.pending}" + (if (TLog.lastSentAt > 0) " · son gönderim ${java.text.SimpleDateFormat("HH:mm", java.util.Locale("tr", "TR")).format(java.util.Date(TLog.lastSentAt))}" else "") +
                    (TLog.lastError?.let { " · hata: $it" } ?: "")),
                color = if (TLog.lastError != null) BWarn else BMuted, fontSize = 12.sp)
            if (AppSettings.techLog) Button(
                onClick = { sending = true; sendMsg = "Gönderiliyor…"; TLog.sendNow(null) { sendMsg = it; sending = false } },
                enabled = !sending, modifier = Modifier.fillMaxWidth().height(44.dp),
                colors = ButtonDefaults.buttonColors(containerColor = BBlue, contentColor = Color.White)
            ) { Text("📤 Logları şimdi gönder", fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
            sendMsg?.let { Text(it, color = BFg, fontSize = 12.sp) }
        }
    }
}

/**
 * Radar / çevirme işaretleme: büyük iki düğme. Konum, düğmeye basıldığı anda alınır
 * (seçim yapılırken araç ilerlese de nokta doğru kalır). 10 sn içinde seçilmezse kapanır.
 */
@Composable
fun MarkDialog(at: LatLng?, onDone: () -> Unit) {
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(10_000); onDone() }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        containerColor = BPanel,
        title = { Text("Ne gördün?", color = BFg, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Button(onClick = { OurRadar.mark("radar", at); onDone() }, modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BOver, contentColor = Color.White)) {
                    Text("📷  Radar", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Button(onClick = { OurRadar.mark("cevirme", at); onDone() }, modifier = Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = BBlue, contentColor = Color.White)) {
                    Text("👮  Çevirme", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Text("Nokta, düğmeye bastığın yerde kaydedilir. Bütün çalışanların haritasına eklenir.", color = BMuted, fontSize = 13.sp)
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDone) { Text("Vazgeç", color = BFg) } }
    )
}

/** İşaretten sonra 15 sn: "Radar işaretlendi · Geri al". */
@Composable
fun MarkUndoChip() {
    val id = OurRadar.lastMarkId ?: return
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    androidx.compose.runtime.LaunchedEffect(id) { while (true) { kotlinx.coroutines.delay(1000); now = System.currentTimeMillis() } }
    if (now - OurRadar.lastMarkAt > 15_000) return
    Row(
        Modifier.clip(RoundedCornerShape(14.dp)).background(BGlass).border(1.dp, BLine, RoundedCornerShape(14.dp)).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("✓ " + (OurRadar.lastMarkText ?: "İşaretlendi"), color = BOk, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        androidx.compose.material3.TextButton(onClick = { OurRadar.undo(id) }) { Text("Geri al", color = BWarn, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
    }
}

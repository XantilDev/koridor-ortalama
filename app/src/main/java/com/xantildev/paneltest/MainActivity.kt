package com.xantildev.paneltest

import android.app.Activity
import android.app.ActivityOptions
import android.app.Presentation
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** Gösterge paneli testi: tabletin gördüğü tüm ekranları listeler, seçilen ekrana test görüntüsü çizer. */
class MainActivity : Activity() {
    private lateinit var dm: DisplayManager
    private lateinit var list: LinearLayout
    private val shown = mutableMapOf<Int, Presentation>()
    private var report = ""

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) = refresh("eklendi: $id")
        override fun onDisplayRemoved(id: Int) { shown.remove(id); refresh("kaldırıldı: $id") }
        override fun onDisplayChanged(id: Int) = refresh(null)
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        dm = getSystemService(DisplayManager::class.java)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        root.addView(TextView(this).apply {
            text = "Panel Test\nDireksiyon menüsünden göstergeyi \"Tam ekran navigasyon\" yap, sonra Yenile'ye bas. " +
                "Her ekran için \"Sunum çiz\" ve \"Etkinlik aç\" dene; panelde yazı çıkan düğmeyi not et."
            textSize = 18f
        })
        val row = LinearLayout(this)
        row.addView(Button(this).apply { text = "Yenile"; setOnClickListener { refresh(null) } })
        row.addView(Button(this).apply { text = "Raporu kopyala"; setOnClickListener { copy() } })
        row.addView(Button(this).apply { text = "Hepsini kapat"; setOnClickListener { closeAll() } })
        root.addView(row)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(list)
        setContentView(ScrollView(this).apply { addView(root) })
        dm.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        refresh(null)
    }

    override fun onDestroy() {
        dm.unregisterDisplayListener(listener)
        closeAll()
        super.onDestroy()
    }

    private fun closeAll() {
        shown.values.forEach { runCatching { it.dismiss() } }
        shown.clear()
    }

    private fun owner(d: Display): String = runCatching {
        Display::class.java.getMethod("getOwnerPackageName").invoke(d) as? String
    }.getOrNull() ?: "?"

    private fun describe(d: Display, pres: Set<Int>): String {
        val m = d.mode
        val f = d.flags
        val fl = buildList {
            if (f and Display.FLAG_PRESENTATION != 0) add("PRESENTATION")
            if (f and Display.FLAG_PRIVATE != 0) add("PRIVATE")
            if (f and Display.FLAG_SECURE != 0) add("SECURE")
            if (f and Display.FLAG_SUPPORTS_PROTECTED_BUFFERS != 0) add("PROTECTED")
            if (f and Display.FLAG_ROUND != 0) add("ROUND")
        }.joinToString(",")
        return "#${d.displayId} \"${d.name}\" ${m.physicalWidth}x${m.physicalHeight} " +
            "durum=${d.state} sahip=${owner(d)} bayrak=[$fl] sunumListesinde=${d.displayId in pres}"
    }

    private fun refresh(note: String?) {
        if (note != null) Toast.makeText(this, "Ekran $note", Toast.LENGTH_SHORT).show()
        list.removeAllViews()
        val pres = dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION).map { it.displayId }.toSet()
        val all = dm.displays
        val sb = StringBuilder("Panel Test raporu · Android ${android.os.Build.VERSION.RELEASE} · ${android.os.Build.DISPLAY}\n")
        for (d in all) {
            val line = describe(d, pres)
            sb.append(line).append('\n')
            list.addView(TextView(this).apply { text = line; textSize = 16f; setPadding(0, 24, 0, 8) })
            if (d.displayId == Display.DEFAULT_DISPLAY) continue
            val r = LinearLayout(this)
            r.addView(Button(this).apply { text = "Sunum çiz"; setOnClickListener { present(d) } })
            r.addView(Button(this).apply { text = "Etkinlik aç"; setOnClickListener { launch(d) } })
            list.addView(r)
        }
        report = sb.toString()
    }

    private fun present(d: Display) {
        shown.remove(d.displayId)?.let { runCatching { it.dismiss() } }
        try {
            val p = object : Presentation(this, d) {
                override fun onCreate(b: Bundle?) {
                    super.onCreate(b)
                    setContentView(TestView(context, "SUNUM #${d.displayId}"))
                }
            }
            p.show()
            shown[d.displayId] = p
            toast("Sunum gösterildi: #${d.displayId} — panele bak")
        } catch (e: Throwable) {
            toast("Sunum hatası #${d.displayId}: ${e.javaClass.simpleName} ${e.message}")
            report += "SUNUM HATA #${d.displayId}: $e\n"
        }
    }

    private fun launch(d: Display) {
        try {
            val o = ActivityOptions.makeBasic().setLaunchDisplayId(d.displayId)
            startActivity(
                Intent(this, PanelActivity::class.java)
                    .putExtra("etiket", "ETKİNLİK #${d.displayId}")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK),
                o.toBundle()
            )
            toast("Etkinlik gönderildi: #${d.displayId} — panele bak")
        } catch (e: Throwable) {
            toast("Etkinlik hatası #${d.displayId}: ${e.javaClass.simpleName} ${e.message}")
            report += "ETKİNLİK HATA #${d.displayId}: $e\n"
        }
    }

    private fun copy() {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Panel Test", report))
        toast("Rapor kopyalandı")
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
}

class PanelActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(TestView(this, intent.getStringExtra("etiket") ?: "ETKİNLİK"))
    }
}

/** Panelde görünecek test görüntüsü: sayaç döner, böylece canlı çizildiği anlaşılır. */
class TestView(ctx: Context, private val label: String) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private var n = 0
    private val tick = object : Runnable {
        override fun run() { n++; invalidate(); postDelayed(this, 250) }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        c.drawColor(Color.rgb(16, 20, 26))
        p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.04f; p.color = Color.rgb(47, 191, 113)
        val r = h * 0.3f
        c.drawCircle(w * 0.5f, h * 0.5f, r, p)
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER; p.color = Color.WHITE
        p.textSize = r * 0.8f
        c.drawText("${76 + (n / 8) % 10}", w * 0.5f, h * 0.5f + r * 0.28f, p)
        p.textSize = h * 0.08f; p.color = Color.rgb(242, 182, 50)
        c.drawText("KORİDOR TEST · $label", w * 0.5f, h * 0.12f, p)
        p.color = Color.LTGRAY; p.textSize = h * 0.06f
        c.drawText("${width}x${height} · sayaç $n", w * 0.5f, h * 0.94f, p)
        p.color = Color.rgb(229, 50, 45)
        c.drawRect(0f, 0f, w * 0.02f, h, p); c.drawRect(w * 0.98f, 0f, w, h, p)
    }
}

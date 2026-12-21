package hu.isucode.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject

/**
 * A kezdőképernyős widgetek (az „Áttekintés” mellett kilenc új): Rád vár, Kit hívj, Naptár, Új levelek, Claude levelez,
 * Látogatók, Google, Oldalak állapota, Gyorsindító. Mind ugyanabból az egy lekérésből (app/summary → „w”) rajzol,
 * amit a SummaryWorker 15 percenként frissít; pénz egyikben sincs (a kezdőképernyőt más is láthatja).
 */
abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) {
        runCatching { Widgets.renderAll(c, Widgets.last(c)) }
        runCatching {
            IsuWidget.refreshNow(c)
            IsuWidget.schedule(c)
        }
    }

    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) {
        runCatching { Widgets.renderAll(c, Widgets.last(c)) }
    }
}

class RadVarWidget : BaseWidget()
class HivasWidget : BaseWidget()
class NaptarWidget : BaseWidget()
class LevelekWidget : BaseWidget()
class ClaudeWidget : BaseWidget()
class LatogatokWidget : BaseWidget()
class GoogleWidget : BaseWidget()
class OldalakWidget : BaseWidget()
class InditoWidget : BaseWidget()

object Widgets {
    private const val SKY = 0xFF60A5FA.toInt()
    private const val GREEN = 0xFF34D399.toInt()
    private const val RED = 0xFFF87171.toInt()
    private const val AMBER = 0xFFFBBF24.toInt()
    private const val DIM = 0x99FFFFFF.toInt()

    fun last(c: Context): JSONObject? = Vault.prefs(c).getString("last", null)?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun ids(c: Context, cls: Class<*>): IntArray = AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, cls))

    private fun open(c: Context, code: Int, hash: String): PendingIntent {
        val i = Intent(c, MainActivity::class.java).putExtra("hash", hash).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Egy sor: elöl színes, félkövér jelölő (idő, pötty, név), utána a szöveg. */
    private fun line(lead: String, text: String, leadColor: Int = SKY): CharSequence {
        val sb = SpannableStringBuilder()
        if (lead.isNotEmpty()) {
            sb.append(lead)
            sb.setSpan(ForegroundColorSpan(leadColor), 0, lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            sb.setSpan(StyleSpan(Typeface.BOLD), 0, lead.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (text.isNotEmpty()) sb.append("  ")
        }
        sb.append(text)
        return sb
    }

    private fun arr(o: JSONObject?, key: String): JSONArray = o?.optJSONArray(key) ?: JSONArray()

    private fun list(c: Context, layout: Int, title: String, badge: String, lines: List<CharSequence>, empty: String, hash: String, code: Int): RemoteViews {
        val v = RemoteViews(c.packageName, layout)
        v.setTextViewText(R.id.title, title)
        v.setTextViewText(R.id.badge, badge)
        v.setViewVisibility(R.id.badge, if (badge.isEmpty()) View.GONE else View.VISIBLE)
        val rows = intArrayOf(R.id.line1, R.id.line2, R.id.line3, R.id.line4)
        for (k in rows.indices) {
            if (k < lines.size) {
                v.setTextViewText(rows[k], lines[k])
                v.setViewVisibility(rows[k], View.VISIBLE)
            } else {
                v.setViewVisibility(rows[k], View.GONE)
            }
        }
        v.setTextViewText(R.id.empty, empty)
        v.setViewVisibility(R.id.empty, if (lines.isEmpty()) View.VISIBLE else View.GONE)
        v.setOnClickPendingIntent(R.id.root, open(c, code, hash))
        return v
    }

    private fun stat(c: Context, layout: Int, title: String, big: String, sub: String, note: String, chart: Bitmap?, hash: String, code: Int): RemoteViews {
        val v = RemoteViews(c.packageName, layout)
        v.setTextViewText(R.id.title, title)
        v.setTextViewText(R.id.big, big)
        v.setTextViewText(R.id.sub, sub)
        v.setTextViewText(R.id.note, note)
        if (chart != null) v.setImageViewBitmap(R.id.chart, chart)
        v.setOnClickPendingIntent(R.id.root, open(c, code, hash))
        return v
    }

    private fun put(c: Context, cls: Class<*>, build: () -> RemoteViews) {
        val w = ids(c, cls)
        if (w.isEmpty()) return
        runCatching { AppWidgetManager.getInstance(c).updateAppWidget(w, build()) }
    }

    /** Vonaldiagram halvány kitöltéssel (kicsi bitmap, hogy biztosan átférjen a rendszeren). */
    private fun spark(c: Context, values: List<Int>, color: Int): Bitmap {
        val d = c.resources.displayMetrics.density
        val w = (200 * d).toInt().coerceIn(200, 560)
        val h = (52 * d).toInt().coerceIn(52, 150)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        if (values.size < 2) return bmp
        val cv = Canvas(bmp)
        val max = (values.maxOrNull() ?: 0).coerceAtLeast(1).toFloat()
        val pad = 3f * d
        val step = (w - 2 * pad) / (values.size - 1)
        val line = Path()
        val fill = Path()
        var lx = pad
        var ly = h - pad
        values.forEachIndexed { i, value ->
            val x = pad + i * step
            val y = h - pad - (value / max) * (h - 2 * pad - 2 * d)
            if (i == 0) {
                line.moveTo(x, y)
                fill.moveTo(x, h.toFloat())
                fill.lineTo(x, y)
            } else {
                line.lineTo(x, y)
                fill.lineTo(x, y)
            }
            lx = x
            ly = y
        }
        fill.lineTo(lx, h.toFloat())
        fill.close()
        val rgb = color and 0x00FFFFFF
        val pf = Paint(Paint.ANTI_ALIAS_FLAG)
        pf.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), rgb or 0x59000000, rgb, Shader.TileMode.CLAMP)
        cv.drawPath(fill, pf)
        val pl = Paint(Paint.ANTI_ALIAS_FLAG)
        pl.color = color
        pl.style = Paint.Style.STROKE
        pl.strokeWidth = 2.2f * d
        pl.strokeJoin = Paint.Join.ROUND
        pl.strokeCap = Paint.Cap.ROUND
        cv.drawPath(line, pl)
        val dot = Paint(Paint.ANTI_ALIAS_FLAG)
        dot.color = color
        cv.drawCircle(lx, ly, 3.2f * d, dot)
        return bmp
    }

    /** Vízszintes sáv: mennyi ment ki a napi keretből. */
    private fun bar(c: Context, value: Int, max: Int, color: Int): Bitmap {
        val d = c.resources.displayMetrics.density
        val w = (200 * d).toInt().coerceIn(200, 560)
        val h = (12 * d).toInt().coerceIn(12, 40)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val r = h / 2f
        val track = Paint(Paint.ANTI_ALIAS_FLAG)
        track.color = 0x26FFFFFF
        cv.drawRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), r, r, track)
        if (max > 0 && value > 0) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = color
            val fw = (w * (value.toFloat() / max).coerceIn(0f, 1f)).coerceAtLeast(h.toFloat())
            cv.drawRoundRect(RectF(0f, 0f, fw, h.toFloat()), r, r, p)
        }
        return bmp
    }

    private fun ints(a: JSONArray): List<Int> = (0 until a.length()).map { a.optInt(it) }

    fun renderAll(c: Context, d: JSONObject?) {
        val noLogin = Vault.widgetToken(c) == null
        val wait = if (noLogin) "Nyisd meg az appot, és lépj be egyszer." else "Frissítés…"
        val w = d?.optJSONObject("w")

        // Rád vár
        put(c, RadVarWidget::class.java) {
            val o = w?.optJSONObject("radvar")
            val items = arr(o, "items")
            val lines = (0 until minOf(items.length(), 4)).map { line("•", items.optString(it), AMBER) }
            val n = o?.optInt("n") ?: 0
            list(c, R.layout.w_radvar, "Rád vár", if (w == null) "" else n.toString(), lines, if (w == null) wait else "Most semmi nem vár rád. 🎉", "#/ugyfeltabla", 210)
        }

        // Kit hívj
        put(c, HivasWidget::class.java) {
            val o = w?.optJSONObject("hivas")
            val items = arr(o, "items")
            val lines = (0 until minOf(items.length(), 4)).map {
                val x = items.optJSONObject(it)
                line(x?.optString("name") ?: "", x?.optString("sub") ?: "", 0xFFFFFFFF.toInt())
            }
            val n = o?.optInt("n") ?: 0
            list(c, R.layout.w_hivas, "Kit hívj", if (w == null) "" else n.toString(), lines, if (w == null) wait else "Most nincs kit hívni.", "#/ugyfeltabla/telefon", 220)
        }

        // Naptár
        put(c, NaptarWidget::class.java) {
            val o = w?.optJSONObject("naptar")
            val items = arr(o, "items")
            val lines = (0 until minOf(items.length(), 4)).map {
                val x = items.optJSONObject(it)
                val time = x?.optString("time") ?: ""
                val day = x?.optString("day") ?: ""
                val lead = if (x?.optBoolean("today") == true) (if (time.isNotEmpty()) time else "ma") else (if (time.isNotEmpty()) "$day $time" else day)
                line(lead, x?.optString("title") ?: "", if (x?.optBoolean("today") == true) SKY else DIM)
            }
            val n = o?.optInt("today") ?: 0
            list(c, R.layout.w_naptar, "Naptár", if (w == null) "" else "ma $n", lines, if (w == null) wait else "A következő napokban nincs teendő.", "#/naptar", 230)
        }

        // Új levelek
        put(c, LevelekWidget::class.java) {
            val o = w?.optJSONObject("mail")
            val items = arr(o, "items")
            val lines = (0 until minOf(items.length(), 4)).map {
                val x = items.optJSONObject(it)
                line(x?.optString("name") ?: "", x?.optString("subject") ?: "", 0xFFFFFFFF.toInt())
            }
            val n = o?.optInt("unread") ?: 0
            list(c, R.layout.w_levelek, "Új levelek", if (w == null) "" else n.toString(), lines, if (w == null) wait else "Nincs olvasatlan levél.", "#/postafiok", 240)
        }

        // Oldalak állapota
        put(c, OldalakWidget::class.java) {
            val o = w?.optJSONObject("sites")
            val items = arr(o, "items")
            val lines = (0 until minOf(items.length(), 4)).map {
                val x = items.optJSONObject(it)
                val ok = x?.optBoolean("ok") == true
                line("●", (x?.optString("host") ?: "") + (if (ok) "" else "  – nem érhető el"), if (ok) GREEN else RED)
            }
            val bad = o?.optInt("bad") ?: 0
            val ok = o?.optInt("ok") ?: 0
            list(c, R.layout.w_oldalak, "Oldalak", if (w == null) "" else if (bad > 0) "$bad hiba" else "$ok él", lines, if (w == null) wait else "Még nincs felügyelt oldal.", "#/", 250)
        }

        // Claude levelez
        put(c, ClaudeWidget::class.java) {
            val o = w?.optJSONObject("claude")
            if (o == null) {
                stat(c, R.layout.w_claude, "Claude levelez", "–", "", wait, null, "#/ugyfeltabla/claude", 260)
            } else {
                val auto = o.optBoolean("auto")
                val sent = o.optInt("sentToday")
                val max = o.optInt("max")
                val owes = o.optInt("owes")
                val note = if (auto) "${o.optInt("waiting")} válaszra vár · $owes nálam van" else "Szünetel · $owes érdeklődő vár válaszra"
                stat(c, R.layout.w_claude, "Claude levelez", if (auto) "$sent" else "ki", if (auto) "/ $max ma" else "kapcsolva", note, bar(c, if (auto) sent else 0, max, SKY), "#/ugyfeltabla/claude", 260)
            }
        }

        // Látogatók
        put(c, LatogatokWidget::class.java) {
            val o = w?.optJSONObject("visits")
            if (o == null) {
                stat(c, R.layout.w_latogatok, "Látogatók", "–", "", wait, null, "#/latogatok", 270)
            } else {
                val week = o.optInt("week")
                val prev = o.optInt("prevWeek")
                val trend = if (prev > 0) (if (week >= prev) "▲ " else "▼ ") + "${Math.abs((week - prev) * 100 / prev)}% az előző héthez" else "$week a héten"
                stat(c, R.layout.w_latogatok, "Látogatók", o.optInt("today").toString(), "ma · $week a héten", trend, spark(c, ints(arr(o, "series")), SKY), "#/latogatok", 270)
            }
        }

        // Google
        put(c, GoogleWidget::class.java) {
            val o = w?.optJSONObject("gsc")
            if (o == null) {
                stat(c, R.layout.w_google, "Google", "–", "", if (w == null) wait else "Még nincs adat a Search Console-ból.", null, "#/search-console", 280)
            } else {
                val pos = o.optDouble("position", 0.0)
                val note = "${o.optInt("impressions")} megjelenés · átlag ${String.format("%.1f", pos).replace('.', ',')}. hely"
                stat(c, R.layout.w_google, "Google", o.optInt("clicks").toString(), "kattintás / 28 nap", note, spark(c, ints(arr(o, "series")), GREEN), "#/search-console", 280)
            }
        }

        // Gyorsindító
        put(c, InditoWidget::class.java) {
            val v = RemoteViews(c.packageName, R.layout.w_indito)
            val n = w?.optJSONObject("radvar")?.optInt("asks") ?: 0
            v.setTextViewText(R.id.go1label, if (n > 0) "Ügyfelek ($n)" else "Ügyfelek")
            v.setOnClickPendingIntent(R.id.go1, open(c, 291, "#/ugyfeltabla"))
            v.setOnClickPendingIntent(R.id.go2, open(c, 292, "#/naptar"))
            v.setOnClickPendingIntent(R.id.go3, open(c, 293, "#/postafiok"))
            v.setOnClickPendingIntent(R.id.go4, open(c, 294, "#/ai"))
            v
        }
    }
}

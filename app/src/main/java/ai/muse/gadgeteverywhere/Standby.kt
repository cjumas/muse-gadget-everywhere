package ai.muse.gadgeteverywhere

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.service.dreams.DreamService
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import android.widget.ImageView
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import ai.muse.gadgeteverywhere.Ui.dp
import org.json.JSONObject
import java.util.Locale

/** Muse's latest card, for the standby screen. Only in memory: it may be private, and after a restart it is old news. Main thread. */
object LastCard {
    /** In the settings: cards are not kept. */
    const val OFF = "standby_no_card"
    private const val KEEP_MS = 12 * 3_600_000L
    @Volatile internal var now: () -> Long = { SystemClock.elapsedRealtime() }

    class Card internal constructor(val title: String, val text: String, internal val until: Long)
    private var card: Card? = null

    fun keep(request: JSONObject) {
        val title = request.optString("title").trim(); val text = request.optString("text").trim()
        val forMs = if (request.has("ttl_s")) minOf(KEEP_MS, request.optLong("ttl_s") * 1000) else KEEP_MS
        // A picture alone is not shown here, and the card before it is not the latest any more.
        card = if (title.isEmpty() && text.isEmpty()) null else Card(title, text, now() + forMs)
    }

    fun clear() { card = null }

    fun current(context: Context): Card? {
        if (card?.let { now() >= it.until } == true || AppSettings.read(context).optBoolean(OFF)) card = null
        return card
    }
}

/** Updatable standby info blocks. Muse can fill these via a card whose text has
 *  lines starting with 天氣： / 行程： / 股票：, or code can call update(). Placeholders until then. */
object StandbyInfo {
    @Volatile var weather: String = "--°C · 降雨 --%\n等待天氣更新"
    @Volatile var schedule: String = "等待行程更新"
    @Volatile var stocks: String = "等待股票更新"
    fun update(weather: String? = null, schedule: String? = null, stocks: String? = null) {
        weather?.let { this.weather = it }
        schedule?.let { this.schedule = it }
        stocks?.let { this.stocks = it }
    }
    /** Parse "天氣：... / 行程：... / 股票：..." lines from a card; returns true if any matched. */
    fun absorb(text: String): Boolean {
        var hit = false
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.startsWith("天氣：") || line.startsWith("天氣:") -> { weather = line.substring(3).trim(); hit = true }
                line.startsWith("行程：") || line.startsWith("行程:") -> { schedule = line.substring(3).trim(); hit = true }
                line.startsWith("股票：") || line.startsWith("股票:") -> { stocks = line.substring(3).trim(); hit = true }
            }
        }
        return hit
    }
}

/** Top half: huge two-line clock HH over MM plus date. Bottom half: weather / schedule / stocks cards.
 *  Black with orange-white volleyball styling, no emoji. */
class StandbyView(context: Context) : FrameLayout(context) {
    companion object { fun wander(step: Long, seed: Int, max: Int): Int { if (max<=0) return 0; val period=2L*max; val x=((step*7+seed)%period).toInt(); return if(x<=max) x else 2*max-x } }
    private val orange = Color.rgb(255, 122, 0)
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(context.dp(20), context.dp(16), context.dp(20), context.dp(52))
    }
    private fun bigClock(name: String, pattern: String, color: Int) = TextClock(context).apply {
        tag = name
        format12Hour = pattern; format24Hour = pattern
        setTextColor(color); includeFontPadding = false
        typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setLineSpacing(0f, 0.92f)
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }
    private val hour = bigClock("standby_hour", "HH:mm", Color.rgb(30,34,48))
    private val minute = bigClock("standby_minute", "", orange).apply{visibility=View.GONE}
    private val date = TextClock(context).apply {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "EEEEMMMMd")
        format12Hour = pattern; format24Hour = pattern
        textSize = 20f; setTextColor(Color.rgb(90,95,110)); gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD; setPadding(0, context.dp(12), 0, 0)
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }
    private fun card(tagName: String, heading: String): Pair<View, TextView> {
        val content = TextView(context).apply {
            tag = tagName; textSize = 21f; setTextColor(Color.rgb(30,34,48))
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(0f, 1.15f); setPadding(0, context.dp(4), 0, 0)
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(18), context.dp(10), context.dp(18), context.dp(10))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(16).toFloat()
                setColor(Color.WHITE)
                setStroke(context.dp(1), Color.rgb(230,230,235))
            }
            addView(TextView(context).apply {
                text = heading; textSize = 15f; setTextColor(orange)
                typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.18f
            })
            addView(content)
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f).apply {
                bottomMargin = context.dp(10)
            }
        }
        return box to content
    }
    private val weatherCard = card("standby_weather", "天氣")
    private val scheduleCard = card("standby_schedule", "行程")
    private val stocksCard = card("standby_stocks", "股票")
    private var carousel: ImageView? = null
    private val footer = TextView(context).apply {
        tag = "standby_connection"; textSize = 13f
        setTextColor(context.getColor(R.color.ink_dim)); gravity = Gravity.CENTER; maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    }
    private val observer: () -> Unit = { refresh() }
    private val tick = object : Runnable { override fun run() { refresh(); postDelayed(this, 5000) } }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        setBackgroundColor(Color.WHITE)
        setWillNotDraw(false)
        fun bar(widthDp: Int, heightDp: Int, color: Int, topDp: Int): View = View(context).apply {
            setBackgroundColor(color)
            layoutParams = LinearLayout.LayoutParams(context.dp(widthDp), context.dp(heightDp)).apply {
                gravity = Gravity.CENTER_HORIZONTAL; topMargin = context.dp(topDp)
            }
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 0.8f)
            addView(date)
            addView(hour)
            addView(bar(120, 4, Color.WHITE, 8))
            addView(minute)
        }
        val widgets = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, context.dp(110))
            listOf(weatherCard.first, scheduleCard.first, stocksCard.first).forEach {
                it.layoutParams = LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply{ setMargins(context.dp(4),0,context.dp(4),context.dp(8)) }
                addView(it)
            }
        }
        val image = ImageView(context).apply {
            tag = "standby_carousel"; scaleType = ImageView.ScaleType.CENTER_CROP
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        }
        carousel = image
        val funcs = TextView(context).apply {
            text = "待機畫面　語音對話　天氣　行程　股票　鬧鐘　設定"
            textSize = 15f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setBackgroundColor(Color.rgb(18,18,22)); setPadding(0, context.dp(14), 0, context.dp(14))
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 2.2f)
            addView(widgets); addView(image); addView(funcs)
        }
        column.addView(top); column.addView(bottom); column.addView(footer)
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat(); val h = height.toFloat()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = context.dp(3).toFloat()
        paint.color = Color.argb(46, 255, 122, 0)
        val r = w * 0.42f; val cx = w * 1.02f; val cy = -r * 0.35f
        canvas.drawCircle(cx, cy, r, paint)
        paint.color = Color.argb(30, 255, 255, 255)
        canvas.drawArc(cx - r, cy - r * 0.45f, cx + r, cy + r * 1.1f, 15f, 150f, false, paint)
        canvas.drawArc(cx - r * 1.15f, cy - r, cx + r * 0.35f, cy + r, 40f, 130f, false, paint)
        paint.style = Paint.Style.FILL
        paint.color = orange
        canvas.drawPath(Path().apply {
            moveTo(0f, h); lineTo(0f, h * 0.965f); lineTo(w, h * 0.905f); lineTo(w, h); close()
        }, paint)
        paint.color = Color.WHITE
        canvas.drawPath(Path().apply {
            moveTo(0f, h * 0.958f); lineTo(w, h * 0.898f); lineTo(w, h * 0.905f); lineTo(0f, h * 0.965f); close()
        }, paint)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec); val h = MeasureSpec.getSize(heightMeasureSpec)
        // Two lines inside the top half: each ~19% of the height, date and rules fill the rest.
        var size = h * 0.11f
        val probe = android.text.TextPaint().apply { typeface = Typeface.DEFAULT_BOLD; textSize = size }
        val wide = probe.measureText("88:88"); val room = w * 0.84f
        if (wide > room) size *= room / wide
        if (hour.textSize != size) {
            hour.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            minute.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); WakeWord.observe(observer); CallSession.observe(observer); tick.run() }
    override fun onDetachedFromWindow() { removeCallbacks(tick); WakeWord.unobserve(observer); CallSession.unobserve(observer); super.onDetachedFromWindow() }

    internal fun refresh() {
        val locked = Hardware.isLocked(context)
        val card = if (locked) null else LastCard.current(context)
        if (card != null) StandbyInfo.absorb(card.text)
        fun set(view: TextView, text: String) { if (view.text.toString() != text) view.text = text }
        set(weatherCard.second, StandbyInfo.weather)
        val alarmText = Alarms.next(context)?.let {
            val time = DateUtils.formatDateTime(context, it.at, DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY)
            context.getString(R.string.standby_next, listOf(time, if (locked) "" else it.label).filter { part -> part.isNotEmpty() }.joinToString(" · "))
        }
        set(scheduleCard.second, listOfNotNull(
            StandbyInfo.schedule.takeIf { it.isNotBlank() }, alarmText
        ).joinToString("\n"))
        set(stocksCard.second, StandbyInfo.stocks)
        val mic = when {
            CallSession.isLive() -> context.getString(R.string.standby_call)
            WakeWord.sign() == WakeWord.Sign.LISTENING -> context.getString(R.string.wake_listening)
            else -> null
        }
        set(footer, listOfNotNull(
            mic,
            context.getString(GadgetService.stateLabel(DeviceBridge.current?.connection?.optString("state") ?: GadgetService.lastState))
        ).joinToString(" · "))
        val imgs = intArrayOf(R.drawable.standby_1,R.drawable.standby_2,R.drawable.standby_3,R.drawable.standby_4,R.drawable.standby_5,R.drawable.standby_6,R.drawable.standby_7,R.drawable.standby_8,R.drawable.standby_9,R.drawable.standby_10)
        val idx = ((System.currentTimeMillis() / 600_000) % 10).toInt()
        if (carousel?.tag != idx) { carousel?.tag = idx; carousel?.setImageResource(imgs[idx]) }
        val minuteOfDay = System.currentTimeMillis() / 60_000
        column.translationX = ((minuteOfDay % 5) - 2).toFloat() * context.dp(2)
        column.translationY = (((minuteOfDay / 5) % 5) - 2).toFloat() * context.dp(2)
    }
}

/** The standby screen from the home page. Any press ends it. */
class StandbyActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(StandbyView(this))
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) window.insetsController?.hide(android.view.WindowInsets.Type.systemBars())
        else @Suppress("DEPRECATION") run {
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
        }
    }

    /** On the release, so that it does not reach the screen below. The volume stays the volume. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode in listOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE)) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) finish()
        return true
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) finish()
        return true
    }
}

/** The same as Android's screen saver. */
class StandbyDream : DreamService() {
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        setContentView(StandbyView(this))
    }
}

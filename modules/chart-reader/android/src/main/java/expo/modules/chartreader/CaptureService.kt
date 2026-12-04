package expo.modules.chartreader

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

/**
 * Foreground service: holds the screen-capture session, reads the chart once a second, and shows the floating
 * panel. The panel gives the chosen rule's call, lets the user log the trade they placed in ExpertOption, and
 * asks them to confirm each result. Drag the top text to move the panel, tap it to shrink or expand, long-press
 * it to restart the rules' record.
 */
@Suppress("DEPRECATION")
class CaptureService : Service() {
  companion object {
    const val ACTION_STOP = "expo.modules.chartreader.STOP"
    const val EXTRA_CODE = "resultCode"
    const val EXTRA_DATA = "resultData"
    private const val CHANNEL = "chart-reader"
    private const val NOTIFICATION_ID = 7341

    @Volatile var running = false
      private set
    /** Set by the module so the React Native screen sees every reading. */
    @Volatile var listener: ((Map<String, Any?>) -> Unit)? = null
  }

  private val main = Handler(Looper.getMainLooper())
  private var worker: HandlerThread? = null
  private var workHandler: Handler? = null
  private var projection: MediaProjection? = null
  private var display: VirtualDisplay? = null
  private var reader: ImageReader? = null
  private var tracker: Tracker? = null
  private var exec: ExecWatcher? = null
  private var buffer: IntArray? = null
  private var lastState: Map<String, Any?> = emptyMap()

  // panel views (main thread only)
  private var root: LinearLayout? = null
  private var info: TextView? = null
  private var headline: TextView? = null
  private var buttonsRow: View? = null
  private var confirmBox: LinearLayout? = null
  private var confirmText: TextView? = null
  private var confirmId: Long? = null
  private var expanded = true
  private var flash: String? = null
  private var flashUntil = 0L

  // cached trade summary (worker thread)
  private var tradesVersion = -1
  private var mine: Map<String, Any?> = emptyMap()
  private var toConfirm: Map<String, Any?>? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent == null || intent.action == ACTION_STOP || running) {
      if (intent?.action == ACTION_STOP) stopSelf()
      return START_NOT_STICKY
    }
    startInForeground()
    Session.load(this)

    val code = intent.getIntExtra(EXTRA_CODE, 0)
    val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
      intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
    } else {
      intent.getParcelableExtra<Intent>(EXTRA_DATA)
    }
    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    val proj = data?.let { mpm.getMediaProjection(code, it) }
    if (proj == null) { stopSelf(); return START_NOT_STICKY }
    projection = proj

    tracker = Tracker(Session.candleSeconds, Session.tradeSeconds, Session.payout)
    exec = ExecWatcher(
      onOpen = { up, stake, at -> recordTrade(up, stake, at, "screen") },
      onResult = { id, result, returned -> recordResult(id, result, returned) },
    )

    val thread = HandlerThread("chart-reader").also { it.start() }
    worker = thread
    val handler = Handler(thread.looper)
    workHandler = handler

    // Android 14+ requires the callback before the virtual display is created.
    proj.registerCallback(object : MediaProjection.Callback() {
      override fun onStop() { main.post { stopSelf() } }
    }, handler)

    val (w, h, dpi) = screenSize()
    val ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
    reader = ir
    display = proj.createVirtualDisplay(
      "chart-reader", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, handler,
    )

    running = true
    showPanel()
    handler.postDelayed(object : Runnable {
      override fun run() {
        if (!running) return
        tick()
        handler.postDelayed(this, 1000)
      }
    }, 800)
    return START_NOT_STICKY
  }

  private fun screenSize(): Triple<Int, Int, Int> {
    val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val dpi = resources.displayMetrics.densityDpi
    return if (Build.VERSION.SDK_INT >= 30) {
      val b = wm.maximumWindowMetrics.bounds
      Triple(b.width(), b.height(), dpi)
    } else {
      val m = DisplayMetrics()
      wm.defaultDisplay.getRealMetrics(m)
      Triple(m.widthPixels, m.heightPixels, dpi)
    }
  }

  /** Runs on the worker thread once a second. */
  private fun tick() {
    val t = tracker ?: return
    t.payout = Session.payout
    val now = System.currentTimeMillis()
    val image = try { reader?.acquireLatestImage() } catch (e: Exception) { null }
    var state: Map<String, Any?> = lastState.filterKeys { it == "status" || it == "message" }
    if (image != null) {
      val w = image.width
      val h = image.height
      val pixels: IntArray
      try {
        val plane = image.planes[0]
        val buf = plane.buffer
        val ps = plane.pixelStride
        val rs = plane.rowStride
        pixels = buffer?.takeIf { it.size == w * h } ?: IntArray(w * h).also { buffer = it }
        // The detectors read the top bar (balance, open-trade badge) and the chart band.
        for (y in (h * 0.04).toInt() until minOf(h, (h * 0.80).toInt() + 1)) {
          var off = y * rs
          val row = y * w
          for (x in 0 until w) {
            val r = buf.get(off).toInt() and 0xff
            val g = buf.get(off + 1).toInt() and 0xff
            val b = buf.get(off + 2).toInt() and 0xff
            pixels[row + x] = (r shl 16) or (g shl 8) or b
            off += ps
          }
        }
      } finally {
        image.close()
      }
      val reading = Detector.read(pixels, w, h)
      state = when (reading) {
        is Reading.NotChart -> { t.expire(now); mapOf("status" to "waiting", "message" to reading.reason) }
        is Reading.Chart -> {
          t.feed(reading.slots, now)
          mapOf("status" to "reading", "candles" to reading.slots.size)
        }
      }
      // Your own trades: only on the chart screen, where ExpertOption draws them.
      val onChartScreen = reading is Reading.Chart || (reading as Reading.NotChart).reason != "not on a chart screen"
      if (onChartScreen) {
        try {
          exec?.step(ExecScan.scan(pixels, w, h), pixels, w, h, now, Session.tradeSeconds)
        } catch (e: Exception) {
          // Never let trade reading stop the chart reader.
        }
      }
    } else {
      t.expire(now)
    }

    // Chart estimates for the user's trades.
    if (t.settled.isNotEmpty()) {
      val done = ArrayList(t.settled)
      t.settled.clear()
      for ((id, result) in done) {
        TradeStore.update(this, id) { tr ->
          if (tr.optString("status") != "open") return@update
          if (result != null) {
            tr.put("estimate", result); tr.put("result", result); tr.put("status", "estimated")
          } else {
            tr.put("status", "unknown")
          }
        }
      }
    }
    refreshTrades()

    lastState = state + summary(t) + mapOf("mine" to mine, "confirm" to toConfirm)
    val snapshot = lastState
    main.post { render(snapshot) }
    listener?.invoke(snapshot)
  }

  /** Recompute the user's own totals when the trade file changed. Worker thread. */
  private fun refreshTrades() {
    if (TradeStore.version == tradesVersion) return
    tradesVersion = TradeStore.version
    val all = TradeStore.all(this)
    val startOfDay = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    fun totals(list: List<JSONObject>): Map<String, Any?> {
      var w = 0; var l = 0; var ties = 0; var profit = 0.0
      for (tr in list) {
        when (tr.optString("result")) { "win" -> w++; "loss" -> l++; "tie" -> ties++ }
        profit += TradeStore.profit(tr)
      }
      return mapOf("wins" to w, "losses" to l, "ties" to ties, "profit" to profit)
    }
    mine = mapOf(
      "today" to totals(all.filter { it.getLong("openedAt") >= startOfDay }),
      "all" to totals(all),
      "open" to all.count { it.optString("status") == "open" },
    )
    toConfirm = TradeStore.nextToConfirm(this)?.let { TradeStore.toMap(it) }
  }

  private fun summary(t: Tracker): Map<String, Any?> = mapOf(
    "breakEven" to t.breakEven,
    "payout" to t.payout,
    "candlesPerTrade" to t.k,
    "recent" to t.lastSeen,
    "notice" to t.notice,
    "rule" to (Session.rule?.name ?: "AUTO"),
    "call" to t.bestSignal(Session.rule)?.let { if (it.call == 'U') "up" else "down" },
    "signal" to t.bestSignal(Session.rule)?.let { sg ->
      mapOf(
        "rule" to sg.rule.name, "label" to sg.rule.label, "call" to if (sg.call == 'U') "up" else "down",
        "rate" to sg.rate, "low" to sg.low, "high" to sg.high, "n" to sg.n,
        "decision" to sg.decision, "reason" to sg.reason,
      )
    },
    "closesIn" to t.secondsToClose(System.currentTimeMillis()),
    "rules" to Tracker.Rule.values().map { rule ->
      val r = t.record(rule)
      mapOf(
        "id" to rule.name,
        "label" to rule.label,
        "call" to (t.calls[rule]?.let { if (it == 'U') "up" else "down" }),
        "wins" to r.wins,
        "losses" to r.losses,
        "ties" to r.ties,
        "verdict" to t.verdict(rule),
      )
    },
  )

  /** The user tapped "I took UP/DOWN". Worker thread. */
  private fun logTrade(up: Boolean) {
    val now = System.currentTimeMillis()
    if (exec?.hasRecent(up, now) == true) {
      main.post { flash = "Already recorded from the screen"; flashUntil = System.currentTimeMillis() + 4000; render(lastState) }
      return
    }
    val id = recordTrade(up, null, now, "manual") ?: return
    exec?.addManual(id, up, now, Session.stake)
  }

  /** Save a trade (from the screen or a tap). Returns its id. Worker thread. */
  private fun recordTrade(up: Boolean, readStake: Double?, now: Long, source: String): Long? {
    val t = tracker
    val sig = t?.bestSignal(Session.rule)
    val call = sig?.call
    val trade = JSONObject()
      .put("id", now)
      .put("openedAt", now)
      .put("asset", Session.asset)
      .put("direction", if (up) "up" else "down")
      .put("stake", readStake ?: Session.stake)
      .put("source", source)
      .put("payout", Session.payout)
      .put("tradeSeconds", Session.tradeSeconds)
      .put("rule", sig?.rule?.label ?: (Session.rule?.label ?: "Auto"))
      .put("decision", sig?.decision ?: JSONObject.NULL)
      .put("confidence", sig?.rate ?: JSONObject.NULL)
      .put("ruleCall", call?.let { if (it == 'U') "up" else "down" } ?: JSONObject.NULL)
      .put("result", JSONObject.NULL)
      .put("estimate", JSONObject.NULL)
      .put("profit", 0.0)
    val tracked = t?.openTrade(now, up, now) ?: false
    trade.put("status", if (tracked) "open" else "unknown")
    TradeStore.add(this, trade)
    val msg = String.format(
      Locale.US, "%s %s %s  $%.2f on %s", if (source == "screen") "Saw your" else "Logged", if (up) "▲" else "▼",
      if (up) "UP" else "DOWN", readStake ?: Session.stake, Session.asset,
    )
    main.post { flash = msg; flashUntil = System.currentTimeMillis() + 5000; render(lastState) }
    return now
  }

  /** ExpertOption showed the trade's result: that is the real outcome. Worker thread. */
  private fun recordResult(id: Long, result: String, returned: Double) {
    TradeStore.update(this, id) { tr ->
      tr.put("result", result)
      tr.put("status", "confirmed")
      tr.put("resultSource", "screen")
      tr.put("returned", returned)
      val stake = tr.optDouble("stake")
      // A win shows stake + profit: that gives the real payout of this trade.
      if (result == "win" && stake > 0) tr.put("payout", Math.round((returned / stake - 1) * 1000) / 1000.0)
    }
    val msg = when (result) {
      "win" -> String.format(Locale.US, "Result: WIN  (+$%.2f back)", returned)
      "tie" -> "Result: TIE (stake back)"
      else -> "Result: LOSS"
    }
    main.post { flash = msg; flashUntil = System.currentTimeMillis() + 5000; render(lastState) }
  }

  private fun money(v: Double) = (if (v < 0) "-$" else "+$") + String.format(Locale.US, "%.2f", abs(v))

  @Suppress("UNCHECKED_CAST")
  private fun render(s: Map<String, Any?>) {
    val view = info ?: return
    val be = (s["breakEven"] as? Double) ?: (1 / (1 + Session.payout))
    val rules = (s["rules"] as? List<Map<String, Any?>>) ?: emptyList()
    val waiting = s["status"] != "reading"
    val today = (s["mine"] as? Map<String, Any?>)?.get("today") as? Map<String, Any?>
    val call = s["call"]
    val sb = StringBuilder()

    val sig = s["signal"] as? Map<String, Any?>
    val closesIn = s["closesIn"] as? Int
    val next = if (closesIn != null) "next in ${closesIn}s" else ""
    // Headline: what to do now, big. Details below in small type.
    headline?.text = when {
      waiting -> "Waiting for chart…"
      sig == null || call == null -> "No signal"
      else -> {
        val rate = sig["rate"] as? Double
        String.format(
          Locale.US, "%s  %s  %s", sig["decision"], if (call == "up") "▲ UP" else "▼ DOWN",
          if (rate == null) "" else String.format(Locale.US, "%.0f%%", rate * 100),
        ).trim()
      }
    }
    if (waiting) {
      sb.append("Open an ExpertOption chart")
    } else if (sig == null || call == null) {
      sb.append("Rule has no call on this candle · ").append(next)
    } else {
      val rate = sig["rate"] as? Double
      if (rate != null) sb.append(String.format(
        Locale.US, "Likely %.0f–%.0f%% · need %.1f%%\n", (sig["low"] as Double) * 100, (sig["high"] as Double) * 100, be * 100,
      ))
      sb.append(String.format(Locale.US, "%s · %s · n=%d", sig["label"], sig["reason"], sig["n"] as Int))
      if (next.isNotEmpty()) sb.append(" · ").append(next)
    }
    val f = flash
    if (f != null && System.currentTimeMillis() < flashUntil) sb.append("\n» ").append(f)
    if (today != null) {
      val w = today["wins"] as Int; val l = today["losses"] as Int; val ti = today["ties"] as Int
      val rate = if (w + l > 0) String.format(Locale.US, " %.0f%%", 100.0 * w / (w + l)) else ""
      sb.append(String.format(Locale.US, "\nToday: %dW %dL %dT%s  %s", w, l, ti, rate, money(today["profit"] as Double)))
    }
    if (expanded) {
      sb.append("\n").append(Session.asset).append(String.format(Locale.US, "  $%.0f  %.0f%% payout  %ds", Session.stake, Session.payout * 100, Session.tradeSeconds))
      sb.append(String.format(Locale.US, "\nNeed %.1f%% wins to break even", be * 100))
      if (!waiting) sb.append("\nLast candles: ${s["recent"]}")
      (s["notice"] as? String)?.let { sb.append("\n! $it") }
      sb.append("\nRules on this chart:")
      for (r in rules) {
        val w = r["wins"] as Int
        val l = r["losses"] as Int
        val rate = if (w + l > 0) String.format(Locale.US, "%.0f%%", 100.0 * w / (w + l)) else "--"
        sb.append(String.format(Locale.US, "\n%s %-13s %3dW %3dL %4s %s", arrow(r["call"]), r["label"], w, l, rate, r["verdict"]))
      }
      sb.append("\nYour trades are recorded automatically.\nTap to shrink · drag to move · not advice")
    }
    view.text = sb.toString()
    buttonsRow?.visibility = if (expanded) View.VISIBLE else View.GONE
    (root?.background as? GradientDrawable)?.setStroke(
      if (sig?.get("decision") == "TAKE") dpx(3f) else dpx(1f),
      if (sig?.get("decision") == "TAKE") 0xFF3D9BFF.toInt() else 0xFF5A6478.toInt(),
    )

    val c = s["confirm"] as? Map<String, Any?>
    val box = confirmBox ?: return
    if (c == null) {
      box.visibility = View.GONE; confirmId = null
    } else {
      confirmId = (c["id"] as Double).toLong()
      val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date((c["openedAt"] as Double).toLong()))
      val dir = if (c["direction"] == "up") "▲ UP" else "▼ DOWN"
      val est = when (c["estimate"]) {
        "win" -> "chart says WIN"; "loss" -> "chart says LOSS"; "tie" -> "chart says TIE"
        else -> "chart could not tell"
      }
      confirmText?.text = "$time $dir ${c["asset"]}: $est. Your result?"
      box.visibility = View.VISIBLE
    }
  }

  private fun dpx(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

  private fun arrow(call: Any?) = when (call) { "up" -> "▲"; "down" -> "▼"; else -> "–" }

  @SuppressLint("ClickableViewAccessibility")
  private fun showPanel() {
    val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt() }
    // Neutral colors only: the detector looks for green and red, so the panel must never use them.
    fun label(size: Float) = TextView(this).apply {
      typeface = Typeface.MONOSPACE
      setTextColor(0xFFF2F4F8.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    }
    fun button(text: String, onClick: () -> Unit) = TextView(this).apply {
      this.text = text
      setTextColor(0xFFFFFFFF.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
      typeface = Typeface.DEFAULT_BOLD
      gravity = Gravity.CENTER
      minHeight = dp(40f)
      setPadding(dp(8f), dp(6f), dp(8f), dp(6f))
      background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(0xFF3B4558.toInt()) }
      setOnClickListener { onClick() }
    }
    fun row(vararg views: View) = LinearLayout(this).apply {
      orientation = LinearLayout.HORIZONTAL
      for (v in views) addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(3f), dp(6f), dp(3f), 0)
      })
    }

    val infoView = label(11f).apply { text = "Chart reader starting…"; setTextColor(0xFFC9D0DC.toInt()) }
    val headView = TextView(this).apply {
      setTextColor(0xFFFFFFFF.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
      typeface = Typeface.DEFAULT_BOLD
      text = "Starting…"
    }
    val header = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      addView(headView)
      addView(infoView)
    }
    // Backup for when the screen reading misses a trade.
    val upBtn = button("+ log ▲ UP") { workHandler?.post { logTrade(true) } }
    val downBtn = button("+ log ▼ DOWN") { workHandler?.post { logTrade(false) } }
    val btnRow = row(upBtn, downBtn)
    val cText = label(11f)
    fun answer(result: String) {
      val id = confirmId ?: return
      confirmBox?.visibility = View.GONE
      workHandler?.post { TradeStore.setResult(this, id, result) }
    }
    val cBox = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      visibility = View.GONE
      setPadding(0, dp(8f), 0, 0)
      addView(cText)
      addView(row(button("Won") { answer("win") }, button("Lost") { answer("loss") }, button("Tie") { answer("tie") }))
    }
    val panel = LinearLayout(this).apply {
      orientation = LinearLayout.VERTICAL
      setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
      background = GradientDrawable().apply {
        cornerRadius = dp(12f).toFloat()
        setColor(0xEE202633.toInt())
        setStroke(dp(1f), 0xFF5A6478.toInt())
      }
      addView(header)
      addView(btnRow)
      addView(cBox)
    }

    val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else WindowManager.LayoutParams.TYPE_PHONE
    val params = WindowManager.LayoutParams(
      dp(300f), WindowManager.LayoutParams.WRAP_CONTENT, type,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(8f); y = dp(140f) }

    var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var downAt = 0L; var moved = false
    val longPress = Runnable {
      workHandler?.post { tracker?.reset("Rules' record restarted by you") }
      flash = "Rules' record restarted (your trades are kept)"; flashUntil = System.currentTimeMillis() + 4000
      render(lastState)
    }
    header.setOnTouchListener { _, e ->
      when (e.action) {
        MotionEvent.ACTION_DOWN -> {
          downX = e.rawX; downY = e.rawY; startX = params.x; startY = params.y
          downAt = System.currentTimeMillis(); moved = false
          main.postDelayed(longPress, 800)
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = e.rawX - downX; val dy = e.rawY - downY
          if (moved || abs(dx) > 12 || abs(dy) > 12) {
            if (!moved) main.removeCallbacks(longPress)
            moved = true
            params.x = startX + dx.toInt(); params.y = startY + dy.toInt()
            wm.updateViewLayout(panel, params)
          }
        }
        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
          main.removeCallbacks(longPress)
          if (!moved && e.action == MotionEvent.ACTION_UP && System.currentTimeMillis() - downAt < 800) {
            expanded = !expanded
            render(lastState)
          }
        }
      }
      true
    }
    wm.addView(panel, params)
    root = panel
    info = infoView
    headline = headView
    buttonsRow = btnRow
    confirmBox = cBox
    confirmText = cText
  }

  private fun startInForeground() {
    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    if (Build.VERSION.SDK_INT >= 26) {
      nm.createNotificationChannel(NotificationChannel(CHANNEL, "Chart reader", NotificationManager.IMPORTANCE_LOW))
    }
    val stop = PendingIntent.getService(
      this, 1, Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL) else Notification.Builder(this)
    val notification = builder
      .setSmallIcon(android.R.drawable.ic_menu_view)
      .setContentTitle("Chart reader is on")
      .setContentText("Reading the screen once a second. Screen images stay on the phone.")
      .setOngoing(true)
      .addAction(Notification.Action.Builder(null, "Stop", stop).build())
      .build()
    if (Build.VERSION.SDK_INT >= 29) {
      startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
    } else {
      startForeground(NOTIFICATION_ID, notification)
    }
  }

  override fun onDestroy() {
    running = false
    main.removeCallbacksAndMessages(null)
    root?.let { v -> try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {} }
    root = null; info = null; headline = null; buttonsRow = null; confirmBox = null; confirmText = null
    display?.release(); display = null
    reader?.close(); reader = null
    projection?.stop(); projection = null
    // Trades still running can no longer be settled from the chart: the user sets their result in the app.
    TradeStore.all(this).filter { it.optString("status") == "open" }.forEach { tr ->
      TradeStore.update(this, tr.getLong("id")) { it.put("status", "unknown") }
    }
    worker?.quitSafely(); worker = null
    listener?.invoke(mapOf("status" to "stopped"))
    super.onDestroy()
  }
}

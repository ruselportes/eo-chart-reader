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
import android.widget.TextView
import kotlin.math.abs

/**
 * Foreground service that holds the screen-capture session, reads the chart once a second and shows the
 * result in a small floating panel. Tap the panel to expand or shrink it, drag to move it, long-press to
 * restart the track record.
 */
@Suppress("DEPRECATION")
class CaptureService : Service() {
  companion object {
    const val ACTION_STOP = "expo.modules.chartreader.STOP"
    const val EXTRA_CODE = "resultCode"
    const val EXTRA_DATA = "resultData"
    const val EXTRA_CANDLE = "candleSeconds"
    const val EXTRA_TRADE = "tradeSeconds"
    const val EXTRA_PAYOUT = "payout"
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
  private var panel: TextView? = null
  private var panelParams: WindowManager.LayoutParams? = null
  private var expanded = true
  private var tracker: Tracker? = null
  private var buffer: IntArray? = null
  private var lastState: Map<String, Any?> = emptyMap()

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent == null || intent.action == ACTION_STOP || running) {
      if (intent?.action == ACTION_STOP) stopSelf()
      return START_NOT_STICKY
    }
    startInForeground()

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

    tracker = Tracker(
      intent.getIntExtra(EXTRA_CANDLE, 5),
      intent.getIntExtra(EXTRA_TRADE, 30),
      intent.getDoubleExtra(EXTRA_PAYOUT, 0.90),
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

  /** Runs on the worker thread. */
  private fun tick() {
    val image = try { reader?.acquireLatestImage() } catch (e: Exception) { null } ?: return
    val w = image.width
    val h = image.height
    val pixels: IntArray
    try {
      val plane = image.planes[0]
      val buf = plane.buffer
      val ps = plane.pixelStride
      val rs = plane.rowStride
      pixels = buffer?.takeIf { it.size == w * h } ?: IntArray(w * h).also { buffer = it }
      // Only the chart band is read by the detector.
      for (y in (h * 0.17).toInt() until minOf(h, (h * 0.80).toInt() + 1)) {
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

    val t = tracker ?: return
    val state: Map<String, Any?> = when (val reading = Detector.read(pixels, w, h)) {
      is Reading.NotChart -> mapOf("status" to "waiting", "message" to reading.reason)
      is Reading.Chart -> {
        t.feed(reading.slots, System.currentTimeMillis())
        mapOf("status" to "reading", "candles" to reading.slots.size)
      }
    }
    lastState = state + summary(t)
    val snapshot = lastState
    main.post { render(snapshot) }
    listener?.invoke(snapshot)
  }

  private fun summary(t: Tracker): Map<String, Any?> = mapOf(
    "breakEven" to t.breakEven,
    "payout" to t.payout,
    "candlesPerTrade" to t.k,
    "recent" to t.lastSeen,
    "notice" to t.notice,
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

  @Suppress("UNCHECKED_CAST")
  private fun render(s: Map<String, Any?>) {
    val view = panel ?: return
    val be = (s["breakEven"] as? Double) ?: 0.0
    val rules = (s["rules"] as? List<Map<String, Any?>>) ?: emptyList()
    val waiting = s["status"] != "reading"
    val sb = StringBuilder()
    if (!expanded) {
      if (waiting) sb.append("Chart reader: waiting for chart")
      else sb.append(rules.joinToString("  ") { r -> "${arrow(r["call"])} ${r["label"]}" })
      view.text = sb.toString()
      return
    }
    sb.append("CHART READER  (tap to shrink)\n")
    if (waiting) {
      sb.append("Waiting: ${s["message"]}\nOpen an ExpertOption chart.\n")
    } else {
      sb.append("Last candles: ${s["recent"]}\n")
    }
    (s["notice"] as? String)?.let { sb.append("! $it\n") }
    sb.append(String.format("Break-even win rate: %.1f%%\n", be * 100))
    for (r in rules) {
      val w = r["wins"] as Int
      val l = r["losses"] as Int
      val rate = if (w + l > 0) String.format("%.0f%%", 100.0 * w / (w + l)) else "--"
      sb.append(String.format("%s %-13s %3dW %3dL %4s  %s\n", arrow(r["call"]), r["label"], w, l, rate, r["verdict"]))
    }
    sb.append("Not advice. Past candles do not promise\nfuture ones; the payout favours the house.")
    view.text = sb.toString()
  }

  private fun arrow(call: Any?) = when (call) { "up" -> "▲"; "down" -> "▼"; else -> "–" }

  @SuppressLint("ClickableViewAccessibility")
  private fun showPanel() {
    val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
    val dp = { v: Float -> TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt() }
    // Neutral colors only: the detector looks for green and red, so the panel must not use them.
    val view = TextView(this).apply {
      typeface = Typeface.MONOSPACE
      setTextColor(0xFFF2F4F8.toInt())
      setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
      setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
      background = GradientDrawable().apply {
        cornerRadius = dp(10f).toFloat()
        setColor(0xE6202633.toInt())
        setStroke(dp(1f), 0xFF5A6478.toInt())
      }
      text = "Chart reader starting…"
    }
    val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else WindowManager.LayoutParams.TYPE_PHONE
    val params = WindowManager.LayoutParams(
      WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
      WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
      PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START; x = dp(8f); y = dp(140f) }

    var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var downAt = 0L; var moved = false
    val longPress = Runnable {
      workHandler?.post { tracker?.reset("Record restarted by you") }
      main.post { view.text = "Record restarted" }
    }
    view.setOnTouchListener { v, e ->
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
            wm.updateViewLayout(v, params)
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
    wm.addView(view, params)
    panel = view
    panelParams = params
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
    val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
    else Notification.Builder(this)
    val notification = builder
      .setSmallIcon(android.R.drawable.ic_menu_view)
      .setContentTitle("Chart reader is on")
      .setContentText("Reading the screen once a second. Nothing leaves the phone.")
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
    panel?.let { v -> try { (getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {} }
    panel = null
    display?.release(); display = null
    reader?.close(); reader = null
    projection?.stop(); projection = null
    worker?.quitSafely(); worker = null
    listener?.invoke(mapOf("status" to "stopped"))
    super.onDestroy()
  }
}

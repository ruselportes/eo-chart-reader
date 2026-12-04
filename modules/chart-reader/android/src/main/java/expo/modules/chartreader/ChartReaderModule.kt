package expo.modules.chartreader

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import expo.modules.kotlin.Promise
import expo.modules.kotlin.functions.Queues
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChartReaderModule : Module() {
  private val requestCode = 7342
  private var pending: Promise? = null

  private val context: Context
    get() = appContext.reactContext ?: throw IllegalStateException("No Android context")

  override fun definition() = ModuleDefinition {
    Name("ChartReader")
    Events("onReading", "onTrades")

    OnCreate {
      CaptureService.listener = { state -> sendEvent("onReading", state) }
      TradeStore.onChange = { sendEvent("onTrades", mapOf("version" to TradeStore.version)) }
      appContext.reactContext?.let { Session.load(it) }
    }
    OnDestroy {
      CaptureService.listener = null
      TradeStore.onChange = null
    }

    Function("canDrawOverlays") { Settings.canDrawOverlays(context) }

    Function("openOverlaySettings") {
      val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }

    Function("isRunning") { CaptureService.running }

    Function("getConfig") { Session.load(context); Session.toMap() }

    // Takes effect at once for new trades; candle and trade length apply from the next start.
    Function("configure") { asset: String, stake: Double, payout: Double, candleSeconds: Int, tradeSeconds: Int, rule: String ->
      Session.asset = asset.trim().ifEmpty { "Unknown" }
      Session.stake = stake
      Session.payout = payout
      Session.candleSeconds = candleSeconds
      Session.tradeSeconds = tradeSeconds
      Session.rule = runCatching { Tracker.Rule.valueOf(rule) }.getOrDefault(Tracker.Rule.MOMENTUM)
      Session.save(context)
    }

    Function("getTrades") { TradeStore.all(context).map { TradeStore.toMap(it) } }

    Function("setResult") { id: Double, result: String? ->
      TradeStore.setResult(context, id.toLong(), result?.takeIf { it == "win" || it == "loss" || it == "tie" })
    }

    Function("deleteTrade") { id: Double -> TradeStore.delete(context, id.toLong()) }

    Function("clearTrades") { TradeStore.clear(context) }

    Function("exportCsv") {
      val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
      val rows = TradeStore.all(context).map { t ->
        listOf(
          fmt.format(Date(t.getLong("openedAt"))), t.optString("asset"), t.optString("direction"),
          t.optDouble("stake").toString(), t.optDouble("payout").toString(), t.optInt("tradeSeconds").toString(),
          t.optString("rule"), if (t.isNull("ruleCall")) "" else t.optString("ruleCall"),
          if (t.isNull("result")) "" else t.optString("result"), t.optString("status"),
          String.format(Locale.US, "%.2f", TradeStore.profit(t)),
        ).joinToString(",") { v -> if (v.contains(',') || v.contains('"')) "\"" + v.replace("\"", "\"\"") + "\"" else v }
      }
      (listOf("time,asset,direction,stake,payout,trade_seconds,rule,rule_call,result,status,profit") + rows).joinToString("\n")
    }

    // Asks Android for screen-capture consent, then starts the reader. Resolves false if the user says no.
    AsyncFunction("start") { promise: Promise ->
      val activity = appContext.currentActivity
      if (activity == null) {
        promise.reject("E_NO_ACTIVITY", "The app is not in the foreground", null)
        return@AsyncFunction
      }
      if (!Settings.canDrawOverlays(context)) {
        promise.reject("E_OVERLAY", "Allow 'Display over other apps' first", null)
        return@AsyncFunction
      }
      pending?.resolve(false)
      pending = promise
      val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
      activity.startActivityForResult(mpm.createScreenCaptureIntent(), requestCode)
    }.runOnQueue(Queues.MAIN)

    Function("stop") {
      if (CaptureService.running) {
        context.startService(Intent(context, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
      }
    }

    OnActivityResult { _, payload ->
      if (payload.requestCode != requestCode) return@OnActivityResult
      val promise = pending ?: return@OnActivityResult
      pending = null
      val data = payload.data
      if (payload.resultCode != Activity.RESULT_OK || data == null) {
        promise.resolve(false)
        return@OnActivityResult
      }
      val intent = Intent(context, CaptureService::class.java)
        .putExtra(CaptureService.EXTRA_CODE, payload.resultCode)
        .putExtra(CaptureService.EXTRA_DATA, data)
      try {
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("E_START", e.message ?: "Could not start the reader", e)
      }
    }
  }
}

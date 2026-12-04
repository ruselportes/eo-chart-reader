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

class ChartReaderModule : Module() {
  private val requestCode = 7342
  private var pending: Promise? = null
  private var pendingConfig: Triple<Int, Int, Double>? = null

  private val context: Context
    get() = appContext.reactContext ?: throw IllegalStateException("No Android context")

  override fun definition() = ModuleDefinition {
    Name("ChartReader")
    Events("onReading")

    OnCreate { CaptureService.listener = { state -> sendEvent("onReading", state) } }
    OnDestroy { CaptureService.listener = null }

    Function("canDrawOverlays") { Settings.canDrawOverlays(context) }

    Function("openOverlaySettings") {
      val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }

    Function("isRunning") { CaptureService.running }

    // Asks Android for screen-capture consent, then starts the reader. Resolves false if the user says no.
    AsyncFunction("start") { candleSeconds: Int, tradeSeconds: Int, payout: Double, promise: Promise ->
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
      pendingConfig = Triple(candleSeconds, tradeSeconds, payout)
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
      val config = pendingConfig ?: Triple(5, 30, 0.90)
      if (payload.resultCode != Activity.RESULT_OK || data == null) {
        promise.resolve(false)
        return@OnActivityResult
      }
      val intent = Intent(context, CaptureService::class.java)
        .putExtra(CaptureService.EXTRA_CODE, payload.resultCode)
        .putExtra(CaptureService.EXTRA_DATA, data)
        .putExtra(CaptureService.EXTRA_CANDLE, config.first)
        .putExtra(CaptureService.EXTRA_TRADE, config.second)
        .putExtra(CaptureService.EXTRA_PAYOUT, config.third)
      try {
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("E_START", e.message ?: "Could not start the reader", e)
      }
    }
  }
}

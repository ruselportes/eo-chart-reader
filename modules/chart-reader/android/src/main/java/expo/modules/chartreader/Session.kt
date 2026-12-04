package expo.modules.chartreader

import android.content.Context

/** Settings the floating panel uses when you log a trade. Saved so they survive restarts. */
object Session {
  @Volatile var asset = "EUR/USD"
  @Volatile var stake = 100.0
  @Volatile var payout = 0.90
  @Volatile var candleSeconds = 5
  @Volatile var tradeSeconds = 30
  /** null = Auto: use whichever rule has the best measured record on this chart. */
  @Volatile var rule: Tracker.Rule? = null

  private const val PREFS = "chart-reader"

  fun load(ctx: Context) {
    val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    asset = p.getString("asset", asset) ?: asset
    stake = p.getFloat("stake", stake.toFloat()).toDouble()
    payout = p.getFloat("payout", payout.toFloat()).toDouble()
    candleSeconds = p.getInt("candleSeconds", candleSeconds)
    tradeSeconds = p.getInt("tradeSeconds", tradeSeconds)
    rule = parseRule(p.getString("rule", "AUTO"))
  }

  fun save(ctx: Context) {
    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
      .putString("asset", asset)
      .putFloat("stake", stake.toFloat())
      .putFloat("payout", payout.toFloat())
      .putInt("candleSeconds", candleSeconds)
      .putInt("tradeSeconds", tradeSeconds)
      .putString("rule", rule?.name ?: "AUTO")
      .apply()
  }

  fun parseRule(s: String?): Tracker.Rule? = Tracker.Rule.values().firstOrNull { it.name == s }

  fun toMap(): Map<String, Any?> = mapOf(
    "asset" to asset, "stake" to stake, "payout" to payout,
    "candleSeconds" to candleSeconds, "tradeSeconds" to tradeSeconds, "rule" to (rule?.name ?: "AUTO"),
  )
}

package expo.modules.chartreader

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The user's own trades, kept in a JSON file in the app's private storage so they survive restarts.
 * result: "win" | "loss" | "tie" | null (not known yet).
 * status: "open" (trade running), "estimated" (result read from the chart, not confirmed),
 *         "confirmed" (the user set the result), "unknown" (chart could not settle it; user must set it).
 */
object TradeStore {
  private const val FILE = "trades.json"
  @Volatile var onChange: (() -> Unit)? = null
  /** Bumped on every save, so readers can tell when to reload. */
  @Volatile var version = 0

  private fun file(ctx: Context) = File(ctx.filesDir, FILE)

  @Synchronized
  fun all(ctx: Context): MutableList<JSONObject> {
    val f = file(ctx)
    if (!f.exists()) return mutableListOf()
    return try {
      val arr = JSONArray(f.readText())
      MutableList(arr.length()) { arr.getJSONObject(it) }
    } catch (e: Exception) {
      mutableListOf()
    }
  }

  @Synchronized
  private fun save(ctx: Context, list: List<JSONObject>) {
    val arr = JSONArray()
    list.forEach { arr.put(it) }
    val tmp = File(ctx.filesDir, "$FILE.tmp")
    tmp.writeText(arr.toString())
    tmp.renameTo(file(ctx))
    version++
    onChange?.invoke()
  }

  fun profit(t: JSONObject): Double = when (t.optString("result")) {
    "win" -> t.getDouble("stake") * t.getDouble("payout")
    "loss" -> -t.getDouble("stake")
    else -> 0.0
  }

  @Synchronized
  fun add(ctx: Context, trade: JSONObject) {
    val list = all(ctx)
    list.add(trade)
    save(ctx, list)
  }

  @Synchronized
  fun update(ctx: Context, id: Long, change: (JSONObject) -> Unit): Boolean {
    val list = all(ctx)
    val t = list.firstOrNull { it.getLong("id") == id } ?: return false
    change(t)
    t.put("profit", profit(t))
    save(ctx, list)
    return true
  }

  /** The user's own word on a result always wins over the chart estimate. */
  fun setResult(ctx: Context, id: Long, result: String?) = update(ctx, id) {
    if (result == null) {
      it.put("result", JSONObject.NULL); it.put("status", "unknown")
    } else {
      it.put("result", result); it.put("status", "confirmed")
    }
  }

  @Synchronized
  fun delete(ctx: Context, id: Long) {
    save(ctx, all(ctx).filter { it.getLong("id") != id })
  }

  @Synchronized
  fun clear(ctx: Context) = save(ctx, emptyList())

  /** Oldest trade that has a chart estimate (or no result) and still needs the user's confirmation. */
  fun nextToConfirm(ctx: Context): JSONObject? =
    all(ctx).firstOrNull { it.optString("status") == "estimated" || it.optString("status") == "unknown" }

  fun toMap(t: JSONObject): Map<String, Any?> = mapOf(
    "id" to t.getLong("id").toDouble(),
    "openedAt" to t.getLong("openedAt").toDouble(),
    "asset" to t.optString("asset"),
    "direction" to t.optString("direction"),
    "stake" to t.optDouble("stake"),
    "payout" to t.optDouble("payout"),
    "tradeSeconds" to t.optInt("tradeSeconds"),
    "rule" to t.optString("rule"),
    "ruleCall" to (if (t.isNull("ruleCall")) null else t.optString("ruleCall")),
    "status" to t.optString("status"),
    "result" to (if (t.isNull("result")) null else t.optString("result")),
    "estimate" to (if (t.isNull("estimate")) null else t.optString("estimate")),
    "profit" to profit(t),
    "source" to (if (t.has("source")) t.optString("source") else null),
    "resultSource" to (if (t.has("resultSource")) t.optString("resultSource") else null),
    "decision" to (if (t.isNull("decision")) null else t.optString("decision", null)),
    "confidence" to (if (t.isNull("confidence") || !t.has("confidence")) null else t.optDouble("confidence")),
  )
}

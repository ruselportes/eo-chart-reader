package expo.modules.chartreader

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Turns a stream of chart readings into one candle history and an honest track record for three simple
 * rules. A trade is decided at the close of a finished candle and settles k candles later, where
 * k = trade length / candle length. One trade at a time per rule. Ties (no visible move) refund the stake.
 */
class Tracker(candleSeconds: Int, tradeSeconds: Int, @Volatile var payout: Double) {
  val candleMs = candleSeconds * 1000L
  val k = maxOf(1, (tradeSeconds.toDouble() / candleSeconds).roundToInt())
  val breakEven get() = 1.0 / (1.0 + payout)

  enum class Rule(val label: String) { MOMENTUM("Follow last"), REVERSAL("Fade last"), STREAK3("Fade 3-streak") }

  class Record { var wins = 0; var losses = 0; var ties = 0; val entries = ArrayList<Long>() }

  private val colors = HashMap<Long, Char>()          // candle id -> 'G' / 'R' (finished candles only)
  private val records = Rule.values().associateWith { Record() }
  private var lastId: Long? = null                    // id of the last slot in the previous accepted frame
  private var lastTime = 0L
  private var misses = 0
  var notice: String? = null; private set
  private var noticeAt = 0L
  var calls: Map<Rule, Char?> = emptyMap(); private set
  var lastSeen: String = ""; private set

  // ---- the user's own trades, settled from the chart ----
  /** Id of the candle that is forming now, and when it appeared (to place a tap inside it). */
  var formingId: Long? = null; private set
  private var formingStart = 0L
  private class Pending(val tradeId: Long, val entryRef: Long, val up: Boolean, val giveUpAt: Long)
  private val pending = ArrayList<Pending>()
  /** (trade id, "win" / "loss" / "tie", or null when the chart could not settle it). Drained by the service. */
  val settled = ArrayList<Pair<Long, String?>>()

  /**
   * Register a trade placed now. The entry price is taken as the close nearest the tap: the previous candle's
   * close early in the forming candle, the forming candle's own close late in it. The exit is k candles later.
   */
  fun openTrade(tradeId: Long, up: Boolean, now: Long): Boolean {
    val f = formingId ?: return false
    val ref = if (now - formingStart < candleMs / 2) f - 1 else f
    pending.add(Pending(tradeId, ref, up, now + (k + 3) * candleMs + 30_000))
    return true
  }

  fun reset(reason: String?) {
    colors.clear(); records.values.forEach { it.wins = 0; it.losses = 0; it.ties = 0; it.entries.clear() }
    lastId = null; misses = 0; notice = reason; noticeAt = System.currentTimeMillis(); calls = emptyMap()
    pending.forEach { settled.add(Pair(it.tradeId, null)) }
    pending.clear(); formingId = null
  }

  /** Feed one chart reading. The last slot is the candle still forming, so it is never scored. */
  fun feed(slots: List<Slot>, now: Long) {
    val n = slots.size
    val prev = lastId
    var base: Long // id of slot 0
    if (prev == null || now - lastTime > 60_000) {
      if (prev != null) reset("Paused too long: record restarted")
      base = 0
    } else {
      // The chart scrolled by about (elapsed / candle length) candles: find the shift whose colors agree
      // with what we already have; prefer the one closest to the expected shift.
      val expected = prev + ((now - lastTime).toDouble() / candleMs).roundToInt() - (n - 1)
      var best: Long? = null
      var bestScore = -1.0
      for (d in listOf(0, -1, 1, -2, 2)) {
        val b = expected + d
        var overlap = 0
        var agree = 0
        for (j in 0 until n - 1) {
          val c = slots[j].color ?: continue
          val h = colors[b + j] ?: continue
          overlap++
          if (h == c) agree++
        }
        if (overlap < 5) continue
        val score = agree.toDouble() / overlap
        if (score > bestScore + 1e-9) { bestScore = score; best = b }
      }
      if (best == null || bestScore < 0.8) {
        misses++
        if (misses >= 5) { reset("Chart changed (new asset or scrolled): record restarted"); lastId = null }
        return
      }
      base = best
    }
    misses = 0
    lastId = base + n - 1
    if (formingId != base + n - 1) { formingId = base + n - 1; formingStart = now }
    lastTime = now
    if (notice != null && now - noticeAt > 8_000) notice = null

    for (j in 0 until n - 1) slots[j].color?.let { colors[base + j] = it }

    // Score every trade that is fully visible on this frame and not yet recorded.
    val last = n - 2 // last finished slot
    for ((rule, rec) in records) {
      for (i in 0..last - k) {
        val id = base + i
        if (rec.entries.any { abs(it - id) < k }) continue
        val call = signal(rule, slots, i) ?: continue
        val a = slots[i]; val b = slots[i + k]
        if (b.color == null) continue
        val dy = b.close - a.close // screen y: negative = price went up
        rec.entries.add(id)
        when {
          abs(dy) <= 1 -> rec.ties++
          (dy < 0) == (call == 'U') -> rec.wins++
          else -> rec.losses++
        }
      }
    }
    calls = Rule.values().associateWith { signal(it, slots, last) }

    // Settle the user's trades once entry and exit candles are both finished and visible in one frame.
    val iter = pending.iterator()
    while (iter.hasNext()) {
      val p = iter.next()
      val j1 = (p.entryRef - base).toInt()
      val j2 = j1 + k
      if (j1 >= 0 && j2 <= last && slots[j1].color != null && slots[j2].color != null) {
        val dy = slots[j2].close - slots[j1].close
        val result = when {
          abs(dy) <= 1 -> "tie"
          (dy < 0) == p.up -> "win"
          else -> "loss"
        }
        settled.add(Pair(p.tradeId, result)); iter.remove()
      } else if (now > p.giveUpAt) {
        settled.add(Pair(p.tradeId, null)); iter.remove()
      }
    }
    lastSeen = slots.subList(maxOf(0, n - 1 - 8), n - 1).joinToString("") {
      when (it.color) { 'G' -> "▲"; 'R' -> "▼"; else -> "·" }
    }
  }

  /** 'U' / 'D' for a trade decided at the close of slot i, or null for no trade. */
  private fun signal(rule: Rule, s: List<Slot>, i: Int): Char? {
    val c = s.getOrNull(i)?.color ?: return null
    return when (rule) {
      Rule.MOMENTUM -> if (c == 'G') 'U' else 'D'
      Rule.REVERSAL -> if (c == 'G') 'D' else 'U'
      Rule.STREAK3 -> {
        if (i < 2) return null
        val a = s[i - 1].color; val b = s[i - 2].color
        if (a == c && b == c) (if (c == 'G') 'D' else 'U') else null
      }
    }
  }

  /** Called when no chart is visible: trades that waited too long can no longer be settled from the chart. */
  fun expire(now: Long) {
    val iter = pending.iterator()
    while (iter.hasNext()) {
      val p = iter.next()
      if (now > p.giveUpAt) { settled.add(Pair(p.tradeId, null)); iter.remove() }
    }
  }

  /**
   * The signal to show: among rules with a call now, the one whose measured on-chart record is most convincing
   * (highest lower bound). Confidence = its measured win rate, with a range. The range is wide enough to allow
   * for picking the best of three rules (z = 2.39, i.e. 95% split three ways). TAKE only when the whole range is
   * above break-even and there are at least 30 decided signals; otherwise SKIP.
   */
  class Signal(
    val rule: Rule, val call: Char, val rate: Double?, val low: Double?, val high: Double?, val n: Int,
    val decision: String, val reason: String,
  )

  fun bestSignal(only: Rule?): Signal? {
    // A rule fixed in advance needs the usual 95% range; picking the best of three needs a wider one.
    val z = if (only != null) 1.96 else 2.39
    var best: Signal? = null
    for (rule in Rule.values()) {
      if (only != null && rule != only) continue
      val call = calls[rule] ?: continue
      val r = record(rule)
      val n = r.wins + r.losses
      val (lo, hi) = if (n > 0) wilson(r.wins, n, z) else Pair(null, null)
      val rate = if (n > 0) r.wins.toDouble() / n else null
      val (decision, reason) = when {
        n < 30 -> Pair("SKIP", "only $n past signals")
        lo!! > breakEven -> Pair("TAKE", "whole range above break-even")
        hi!! < breakEven -> Pair("SKIP", "losing on this chart")
        else -> Pair("SKIP", "not proven")
      }
      val sig = Signal(rule, call, rate, lo, hi, n, decision, reason)
      val score = lo ?: -1.0
      if (best == null || score > (best.low ?: -1.0)) best = sig
    }
    return best
  }

  /** Seconds until the forming candle closes (the moment a new signal is decided), or null. */
  fun secondsToClose(now: Long): Int? {
    if (formingId == null) return null
    val left = candleMs - (now - formingStart)
    return if (left >= 0) ((left + 999) / 1000).toInt() else 0
  }

  private fun wilson(wins: Int, n: Int, z: Double): Pair<Double, Double> {
    val p = wins.toDouble() / n
    val d = 1 + z * z / n
    val c = (p + z * z / (2 * n)) / d
    val h = z * sqrt(p * (1 - p) / n + z * z / (4.0 * n * n)) / d
    return Pair(maxOf(0.0, c - h), minOf(1.0, c + h))
  }

  fun record(rule: Rule): Record = records.getValue(rule)

  /** One-sided exact binomial test: chance of at least this many wins if the true rate were break-even. */
  fun pValue(wins: Int, n: Int): Double {
    if (n == 0) return 1.0
    val p = breakEven
    var total = 0.0
    for (x in wins..n) total += exp(lnChoose(n, x) + x * ln(p) + (n - x) * ln(1 - p))
    return minOf(1.0, total)
  }

  private fun lnChoose(n: Int, x: Int): Double {
    var s = 0.0
    for (i in 1..x) s += ln((n - x + i).toDouble() / i)
    return s
  }

  /** Three rules are tested at once, so the bar for "beating break-even" is 0.05 / 3, capped at 0.01. */
  fun verdict(rule: Rule): String {
    val r = record(rule)
    val n = r.wins + r.losses
    if (n < 30) return "too few trades"
    val rate = r.wins.toDouble() / n
    return when {
      pValue(r.wins, n) < 0.01 -> "beating break-even so far"
      rate > breakEven -> "above break-even, could be luck"
      else -> "losing money"
    }
  }
}

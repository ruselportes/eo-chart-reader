package expo.modules.chartreader

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/**
 * Turns a stream of chart readings into one candle history and an honest track record for three simple
 * rules. A trade is decided at the close of a finished candle and settles k candles later, where
 * k = trade length / candle length. One trade at a time per rule. Ties (no visible move) refund the stake.
 */
class Tracker(candleSeconds: Int, tradeSeconds: Int, val payout: Double) {
  val candleMs = candleSeconds * 1000L
  val k = maxOf(1, (tradeSeconds.toDouble() / candleSeconds).roundToInt())
  val breakEven = 1.0 / (1.0 + payout)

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

  fun reset(reason: String?) {
    colors.clear(); records.values.forEach { it.wins = 0; it.losses = 0; it.ties = 0; it.entries.clear() }
    lastId = null; misses = 0; notice = reason; noticeAt = System.currentTimeMillis(); calls = emptyMap()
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

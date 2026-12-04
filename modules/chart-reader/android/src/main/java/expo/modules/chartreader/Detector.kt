package expo.modules.chartreader

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/** One candle slot on the chart grid. color is 'G', 'R' or null (could not read it). y grows downward. */
data class Slot(val color: Char?, val top: Int, val bottom: Int) {
  /** Close position in screen pixels: a green body closes at its top, a red one at its bottom. */
  val close: Int get() = if (color == 'G') top else bottom
}

sealed class Reading {
  data class Chart(val slots: List<Slot>, val pitch: Double, val width: Double) : Reading()
  data class NotChart(val reason: String) : Reading()
}

/**
 * Reads ExpertOption's candle chart from a screenshot. Port of the Python prototype that was checked
 * against the user's screenshots (no candle read as the wrong color; hidden candles come out as unknown).
 * pixels holds 0xRRGGBB values, row by row.
 */
object Detector {
  private const val NONE = 0
  private const val GREEN = 1
  private const val RED = 2

  private fun classify(p: Int): Int {
    val r = (p shr 16) and 0xff
    val g = (p shr 8) and 0xff
    val b = p and 0xff
    if (g > r + 45 && g > b + 15 && g > 90) return GREEN
    if (r > g + 60 && r > b + 50 && r > 120) return RED
    return NONE
  }

  private class Col(val len: Int, val color: Int, val top: Int, val bottom: Int)

  private class Cand(val x: Int, val x2: Int, val color: Int, val top: Int, val bottom: Int) {
    val w get() = x2 - x + 1
  }

  private fun median(v: List<Double>): Double {
    val s = v.sorted()
    val n = s.size
    return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
  }

  fun read(pixels: IntArray, w: Int, h: Int): Reading {
    val top = (h * 0.17).toInt()
    val bot = (h * 0.80).toInt()

    // Chart screens are mostly the dark navy background.
    var dark = 0
    var total = 0
    var y0 = top
    while (y0 < bot) {
      var x0 = 0
      while (x0 < w) {
        val p = pixels[y0 * w + x0]
        val r = (p shr 16) and 0xff
        val g = (p shr 8) and 0xff
        val b = p and 0xff
        if (maxOf(r, g, b) < 40 && b - r < 25) dark++
        total++
        x0 += 17
      }
      y0 += 23
    }
    if (total == 0 || dark.toDouble() / total < 0.6) return Reading.NotChart("not on a chart screen")

    // Per column: the longest vertical run of one candle color.
    val cols = Array(w) { x ->
      var bestLen = 0
      var bestColor = NONE
      var bestTop = 0
      var bestBottom = 0
      var run = 0
      var c0 = NONE
      var start = 0
      for (y in top until bot) {
        val c = classify(pixels[y * w + x])
        if (c != NONE && c == c0) {
          run++
        } else {
          if (c0 != NONE && run > bestLen) {
            bestLen = run; bestColor = c0; bestTop = start; bestBottom = y - 1
          }
          c0 = c; run = if (c != NONE) 1 else 0; start = y
        }
      }
      if (c0 != NONE && run > bestLen) {
        bestLen = run; bestColor = c0; bestTop = start; bestBottom = bot - 1
      }
      Col(bestLen, bestColor, bestTop, bestBottom)
    }
    fun solid(x: Int) = cols[x].color != NONE && cols[x].len >= 3

    // Group neighbouring columns of one color; keep groups that are rectangles (most columns share
    // one top and bottom; wicks are taller, avatar rings are round).
    var cands = ArrayList<Cand>()
    var x = 0
    while (x < w) {
      if (!solid(x)) { x++; continue }
      val c = cols[x].color
      var x2 = x
      while (x2 + 1 < w && cols[x2 + 1].color == c && cols[x2 + 1].len >= 3) x2++
      val group = (x..x2).map { cols[it] }
      val mt = median(group.map { it.top.toDouble() })
      val mb = median(group.map { it.bottom.toDouble() })
      val share = group.count { abs(it.top - mt) <= 2 && abs(it.bottom - mb) <= 2 }.toDouble() / group.size
      val gw = x2 - x + 1
      if (gw >= 0.008 * w && gw <= 0.07 * w && share >= 0.6) cands.add(Cand(x, x2, c, mt.toInt(), mb.toInt()))
      x = x2 + 1
    }
    if (cands.isEmpty()) return Reading.NotChart("no candles found")

    // Candle width = the most common width (partly hidden candles give smaller, scattered widths).
    val widths = cands.map { it.w }
    val mw = widths.maxWithOrNull(compareBy<Int>({ wd -> widths.count { abs(it - wd) <= 0.1 * wd } }, { it }))!!
    cands = ArrayList(cands.filter { it.w >= 0.75 * mw && it.w <= 1.35 * mw })
    val lefts = cands.map { it.x }.sorted()
    val steps = lefts.zipWithNext { a, b -> (b - a).toDouble() }.filter { it >= mw && it <= 1.5 * mw }
    if (steps.isEmpty() || lefts.size < 2) return Reading.NotChart("too few clear candles")

    // Grid: spacing of side-by-side candles, refined by least squares over all clean candles.
    val pitch0 = median(steps)
    var bestErr = Double.MAX_VALUE
    var pitch = pitch0
    var gx0 = lefts[0].toDouble()
    for (p100 in (pitch0 * 97).toInt()..(pitch0 * 103).toInt()) {
      val p = p100 / 100.0
      for (start in lefts) {
        var err = 0.0
        for (lx in lefts) {
          val m = ((lx - start) % p + p) % p
          val d = min(m, p - m)
          err += d * d
        }
        if (err < bestErr) { bestErr = err; pitch = p; gx0 = start.toDouble() }
      }
    }
    val width = median(cands.map { it.w.toDouble() })
    var first = gx0 - floor(gx0 / pitch) * pitch
    if (first - pitch + width * 0.6 > 0) first -= pitch // a candle cut off at the left edge still counts
    var rightmost = -1
    for (cx in w - 1 downTo 0) if (solid(cx)) { rightmost = cx; break }

    // Vote inside each slot: the most common (color, top, bottom) among 8 sample columns.
    val slots = ArrayList<Slot>()
    var k = 0
    while (first + k * pitch + width * 0.5 < w) {
      val a = first + k * pitch
      k++
      if (a > rightmost) break
      val votes = HashMap<Triple<Int, Int, Int>, Int>()
      val raw = HashMap<Triple<Int, Int, Int>, Pair<Int, Int>>()
      for (f in doubleArrayOf(0.15, 0.25, 0.35, 0.45, 0.55, 0.65, 0.75, 0.85)) {
        val sx = (a + width * f).toInt()
        if (sx < 0 || sx >= w || !solid(sx)) continue
        val col = cols[sx]
        val key = Triple(col.color, col.top / 4, col.bottom / 4)
        votes[key] = (votes[key] ?: 0) + 1
        raw.putIfAbsent(key, Pair(col.top, col.bottom))
      }
      val best = votes.maxByOrNull { it.value }
      if (best == null || best.value < 3) {
        slots.add(Slot(null, 0, 0))
      } else {
        val (t, b) = raw[best.key]!!
        slots.add(Slot(if (best.key.first == GREEN) 'G' else 'R', t, b))
      }
    }
    while (slots.isNotEmpty() && slots.last().color == null) slots.removeAt(slots.size - 1)
    if (slots.size < 3) return Reading.NotChart("too few candles read")
    return Reading.Chart(slots, pitch, width)
  }
}

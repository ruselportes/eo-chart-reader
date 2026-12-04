package expo.modules.chartreader

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Finds the user's own trades on ExpertOption's chart screen. Measured on the user's screenshots (1080×2400):
 *  - an open trade shows a filled label ("$100.00") in a brighter green (18,191,125) for BUY or red (255,89,91)
 *    for SELL than the candles (13,144,94) / (198,70,71), about 40 rows tall;
 *  - while any trade is open, a blue counter badge sits at the top right;
 *  - a closed trade shows an outlined box with the profit inside ("+$0.00" for a loss).
 * pixels hold 0xRRGGBB; rows from 4% to 80% of the height must be filled in.
 */
object ExecScan {
  class Box(val color: Char, val left: Int, val top: Int, val right: Int, val bottom: Int)
  class Scan(val badge: Boolean, val openUp: Int, val openDown: Int, val closed: List<Box>)

  private fun labelColor(p: Int): Char? {
    val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
    if (g >= 170 && r < 70 && b in 95..160 && g - r > 120) return 'G'
    if (r >= 235 && g < 120 && b < 125 && r - g > 120) return 'R'
    return null
  }

  private fun outlineColor(p: Int): Char? {
    val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
    if (r > 190 && g < 130 && b < 135 && r - g > 100) return 'R'
    if (g > 150 && g - r > 90 && b < 175) return 'G'
    return null
  }

  fun scan(px: IntArray, w: Int, h: Int): Scan {
    // Badge: mostly blue pixels in the top-right corner.
    val bx0 = (w * 0.915).toInt(); val bx1 = (w * 0.968).toInt()
    val by0 = (h * 0.046).toInt(); val by1 = (h * 0.066).toInt()
    var blue = 0
    for (y in by0 until by1) for (x in bx0 until bx1) {
      val p = px[y * w + x]
      val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
      if (b > 200 && r < 110 && g > 120) blue++
    }
    val badge = blue > 0.25 * (bx1 - bx0) * (by1 - by0)

    val top = (h * 0.17).toInt()
    val bot = (h * 0.80).toInt()
    val minRows = maxOf(10, (h * 0.0075).toInt())
    val wide = 0.06 * w

    // Open labels: blocks of rows with many label-colored pixels (gaps of up to 2 rows allowed for text).
    var up = 0; var down = 0
    var runG = 0; var gapG = 0; var runR = 0; var gapR = 0
    // Closed boxes: per row, runs of outline color 9–25% of the width.
    val runs = HashMap<Int, MutableList<IntArray>>() // y -> [color, xmin, xmax]
    for (y in top until bot) {
      var nG = 0; var nR = 0
      var cur: Char? = null; var start = 0; var last = -10
      val rowRuns = ArrayList<IntArray>()
      fun close() {
        val c = cur ?: return
        val len = last - start + 1
        if (len >= 0.09 * w && len <= 0.25 * w) rowRuns.add(intArrayOf(c.code, start, last))
      }
      for (x in 0 until w) {
        val p = px[y * w + x]
        when (labelColor(p)) { 'G' -> nG++; 'R' -> nR++; else -> {} }
        val oc = outlineColor(p)
        if (oc != null) {
          if (oc == cur && x - last <= 4) { last = x } else { close(); cur = oc; start = x; last = x }
        }
      }
      close()
      if (rowRuns.isNotEmpty()) runs[y] = rowRuns

      if (nG >= wide) { runG++; gapG = 0 } else if (runG > 0 && gapG < 2) { gapG++ } else { if (runG >= minRows) up++; runG = 0; gapG = 0 }
      if (nR >= wide) { runR++; gapR = 0 } else if (runR > 0 && gapR < 2) { gapR++ } else { if (runR >= minRows) down++; runR = 0; gapR = 0 }
    }
    if (runG >= minRows) up++
    if (runR >= minRows) down++

    // Pair a top border with a bottom border 1.2–3% of the height below, same left/right edges, hollow inside.
    val boxes = ArrayList<Box>()
    val used = HashSet<Int>()
    val ys = runs.keys.sorted()
    for (y1 in ys) {
      if (y1 in used) continue
      for (a in runs[y1]!!) {
        var found = false
        for (y2 in (y1 + (h * 0.012).toInt())..minOf(bot - 1, y1 + (h * 0.03).toInt())) {
          val b = runs[y2]?.firstOrNull { it[0] == a[0] && abs(it[1] - a[1]) <= 8 && abs(it[2] - a[2]) <= 8 } ?: continue
          val l = minOf(a[1], b[1]); val r = maxOf(a[2], b[2]); val ym = (y1 + y2) / 2
          var inside = 0; var leftEdge = false; var rightEdge = false
          for (x in l - 8..r + 8) {
            if (x < 0 || x >= w) continue
            if (outlineColor(px[ym * w + x])?.code == a[0]) {
              if (x <= l + 10) leftEdge = true else if (x >= r - 10) rightEdge = true else inside++
            }
          }
          if (leftEdge && rightEdge && inside < 0.35 * (r - l)) {
            boxes.add(Box(a[0].toChar(), l, y1, r, y2))
            for (yy in y1..y2) used.add(yy)
            found = true
            break
          }
        }
        if (found) break
      }
    }
    return Scan(badge, up, down, boxes)
  }
}

/** On-device text recognition (Google ML Kit, bundled model). Screen images never leave the phone. */
object Ocr {
  private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }
  private val money = Regex("""\$\s*([0-9][0-9,]*(?:\.[0-9]{1,2})?)""")

  /** Reads the text in a rectangle of the frame. Must not run on the main thread. */
  fun read(px: IntArray, w: Int, h: Int, l: Int, t: Int, r: Int, b: Int): String? {
    val x0 = l.coerceIn(0, w - 1); val x1 = r.coerceIn(x0, w - 1)
    val y0 = t.coerceIn(0, h - 1); val y1 = b.coerceIn(y0, h - 1)
    val cw = x1 - x0 + 1; val ch = y1 - y0 + 1
    if (cw < 8 || ch < 8) return null
    val arr = IntArray(cw * ch)
    for (y in 0 until ch) for (x in 0 until cw) arr[y * cw + x] = 0xFF000000.toInt() or px[(y0 + y) * w + x0 + x]
    val bmp = Bitmap.createBitmap(arr, cw, ch, Bitmap.Config.ARGB_8888)
    return try {
      Tasks.await(recognizer.process(InputImage.fromBitmap(bmp, 0)), 2, TimeUnit.SECONDS).text
    } catch (e: Exception) {
      null
    } finally {
      bmp.recycle()
    }
  }

  /** First dollar amount in the text, e.g. "+$190.00" -> 190.0. */
  fun amount(text: String?): Double? {
    val m = money.find(text ?: return null) ?: return null
    return m.groupValues[1].replace(",", "").toDoubleOrNull()
  }

  /** The account balance under the top bar ("$9253.00"). */
  fun balance(px: IntArray, w: Int, h: Int): Double? =
    amount(read(px, w, h, (w * 0.15).toInt(), (h * 0.055).toInt(), (w * 0.5).toInt(), (h * 0.09).toInt()))
}

/**
 * Turns scans into trades: a new open label (seen on two frames in a row, with the badge showing) is a trade the
 * user just placed; the outlined box that appears when it expires holds its result. The stake is read from the
 * balance drop, the result from the box ("+$0.00" = loss, the stake back = tie, more = win).
 */
class ExecWatcher(private val onOpen: (up: Boolean, stake: Double?, at: Long) -> Long?, private val onResult: (tradeId: Long, result: String, returned: Double) -> Unit) {
  private class Open(val id: Long, val up: Boolean, val at: Long, val stake: Double?)

  private val open = ArrayList<Open>()
  private var pendingUp = 0; private var pendingDown = 0
  private val balances = ArrayList<Pair<Long, Double>>()
  private var lastBoxes = 0
  private var resolveUntil = 0L

  fun knownOpen(up: Boolean, now: Long, tradeSeconds: Int) =
    open.count { it.up == up && now < it.at + tradeSeconds * 1000L + 4000 }

  /** A trade the user logged by hand: count it so the same label is not logged twice. */
  fun addManual(id: Long, up: Boolean, at: Long, stake: Double) { open.add(Open(id, up, at, stake)) }

  fun hasRecent(up: Boolean, now: Long) = open.any { it.up == up && abs(now - it.at) < 10_000 }

  fun step(scan: ExecScan.Scan, px: IntArray, w: Int, h: Int, now: Long, tradeSeconds: Int) {
    // Balance: read every frame while trades are about, otherwise every few seconds.
    if (scan.badge || open.isNotEmpty() || balances.isEmpty() || now - balances.last().first > 5000) {
      Ocr.balance(px, w, h)?.let { balances.add(Pair(now, it)) }
      while (balances.size > 40 || (balances.isNotEmpty() && now - balances.first().first > 60_000)) balances.removeAt(0)
    }

    // New trades: more labels of a color than trades we know are running, on two frames in a row.
    for (upSide in listOf(true, false)) {
      val seen = if (upSide) scan.openUp else scan.openDown
      val extra = seen - knownOpen(upSide, now, tradeSeconds)
      val pending = if (upSide) pendingUp else pendingDown
      if (scan.badge && extra > 0) {
        if (pending > 0) {
          repeat(extra) {
            val stake = stakeFromBalance(now)
            val id = onOpen(upSide, stake, now - 1000)
            if (id != null) open.add(Open(id, upSide, now - 1000, stake))
          }
          if (upSide) pendingUp = 0 else pendingDown = 0
        } else {
          if (upSide) pendingUp = 1 else pendingDown = 1
        }
      } else {
        if (upSide) pendingUp = 0 else pendingDown = 0
      }
    }

    // Results: when a new outlined box appears, read its amount for a few frames.
    if (scan.closed.size > lastBoxes) resolveUntil = now + 3500
    lastBoxes = scan.closed.size
    if (now <= resolveUntil && scan.closed.isNotEmpty()) {
      val box = scan.closed.maxByOrNull { it.right }!! // newest trades sit furthest right
      val amount = Ocr.amount(Ocr.read(px, w, h, box.left - 4, box.top - 4, box.right + 4, box.bottom + 4))
      val trade = open
        .filter { abs(now - (it.at + tradeSeconds * 1000L)) < 15_000 }
        .minByOrNull { it.at }
      if (amount != null && trade != null) {
        val stake = trade.stake
        val result = when {
          amount < 0.005 -> "loss"
          stake != null && abs(amount - stake) < 0.005 -> "tie"
          else -> "win"
        }
        onResult(trade.id, result, amount)
        open.remove(trade)
        resolveUntil = 0
      }
    }
    // Forget trades long past their expiry (their result is left to the chart estimate or the user).
    open.removeAll { now > it.at + tradeSeconds * 1000L + 30_000 }
  }

  /** The drop in balance over the last few seconds, if it looks like a stake. */
  private fun stakeFromBalance(now: Long): Double? {
    val recent = balances.filter { now - it.first < 8000 }
    if (recent.size < 2) return null
    val before = recent.dropLast(1).maxOf { it.second }
    val after = recent.last().second
    val drop = before - after
    return if (drop >= 0.99) Math.round(drop * 100) / 100.0 else null
  }
}

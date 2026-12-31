/*
 * Copyright 2026 Microduck Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.microduck.companion.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class ObjectMatchResult(
  val matched: Boolean,
  val objectId: String? = null,
  val label: String? = null,
  val score: Double = 0.0,
  val detail: String = "",
)

enum class PrintableToyToken(
  val id: String,
  val labelDe: String,
  val labelEn: String,
) {
  RED_CUBE("red_cube", "Roter Würfel", "Red Cube"),
  BLUE_CUP("blue_cup", "Blauer Becher", "Blue Cup"),
  YELLOW_STAR("yellow_star", "Gelber Stern", "Yellow Star"),
  GREEN_RING("green_ring", "Grüner Ring", "Green Ring"),
}

data class ToyTokenDetection(
  val detected: Boolean,
  val tokenId: String? = null,
  val token: PrintableToyToken? = null,
  val confidence: Float = 0f,
  val coverageRatio: Float = 0f,
  val detail: String = "",
)

/**
 * 100% offline, zero-download visual object feature extractor.
 *
 * Produces a compact, L2-normalized **96-D spatial HSV color histogram + edge-gradient descriptor**
 * purely in RAM in < 15 ms:
 * - 72 dims: 2x2 spatial quadrants × (12 saturation-weighted Hue bins + 3 Saturation bins + 3 Value bins)
 * - 12 dims: center-weighted global 12-bin Hue histogram
 * - 12 dims: 2x2 spatial quadrants × (mean |gx|, mean |gy|, edge magnitude)
 */
object VisualObjectFeatureExtractor {
  const val VECTOR_DIM = 96
  private const val GRID_SIZE = 32
  private const val HUE_BINS = 12

  fun extractFromRgbPixels(width: Int, height: Int, argb: IntArray): List<Double> {
    if (width <= 0 || height <= 0 || argb.size < width * height) {
      return List(VECTOR_DIM) { 0.0 }
    }

    val luma = DoubleArray(GRID_SIZE * GRID_SIZE)
    val quadFeatures = DoubleArray(4 * 18) // 72 dims
    val centerHue = DoubleArray(HUE_BINS)  // 12 dims
    val edgeFeatures = DoubleArray(4 * 3)  // 12 dims

    val quadCounts = IntArray(4)
    var centerHueWeightSum = 0.0

    for (gy in 0 until GRID_SIZE) {
      val sy = min(height - 1, ((gy + 0.5) * height / GRID_SIZE).toInt())
      val qy = if (gy < GRID_SIZE / 2) 0 else 1
      val inCenterY = gy in (GRID_SIZE / 4) until (GRID_SIZE * 3 / 4)

      for (gx in 0 until GRID_SIZE) {
        val sx = min(width - 1, ((gx + 0.5) * width / GRID_SIZE).toInt())
        val qx = if (gx < GRID_SIZE / 2) 0 else 1
        val qIdx = qy * 2 + qx
        val inCenter = inCenterY && (gx in (GRID_SIZE / 4) until (GRID_SIZE * 3 / 4))

        val pixel = argb[sy * width + sx]
        val r = ((pixel shr 16) and 0xFF) / 255.0
        val g = ((pixel shr 8) and 0xFF) / 255.0
        val b = (pixel and 0xFF) / 255.0

        val yLuma = 0.299 * r + 0.587 * g + 0.114 * b
        luma[gy * GRID_SIZE + gx] = yLuma

        val (hDeg, s, v) = rgbToHsv(r, g, b)
        val qBase = qIdx * 18
        quadCounts[qIdx]++

        // Saturation-weighted Hue bin (12 bins, 30° each)
        val hBin = (((hDeg / 30.0).toInt()) % HUE_BINS + HUE_BINS) % HUE_BINS
        val hueWeight = s * (0.25 + 0.75 * v)
        quadFeatures[qBase + hBin] += hueWeight

        // Saturation bin (3 bins)
        val sBin = when {
          s < 0.25 -> 0
          s < 0.60 -> 1
          else -> 2
        }
        quadFeatures[qBase + 12 + sBin] += 1.0

        // Value / brightness bin (3 bins)
        val vBin = when {
          v < 0.30 -> 0
          v < 0.70 -> 1
          else -> 2
        }
        quadFeatures[qBase + 15 + vBin] += 1.0

        // Center-weighted global hue histogram
        val spatialW = if (inCenter) 2.5 else 0.5
        val globalW = hueWeight * spatialW
        centerHue[hBin] += globalW
        centerHueWeightSum += spatialW
      }
    }

    // Normalize quadrant histograms
    for (q in 0 until 4) {
      val cnt = max(1, quadCounts[q]).toDouble()
      val base = q * 18
      for (i in 0 until 12) quadFeatures[base + i] = (quadFeatures[base + i] / cnt) * 2.4
      for (i in 12 until 15) quadFeatures[base + i] = (quadFeatures[base + i] / cnt) * 0.65
      for (i in 15 until 18) quadFeatures[base + i] = (quadFeatures[base + i] / cnt) * 0.45
    }

    val globalDenom = max(1.0, centerHueWeightSum)
    for (i in 0 until HUE_BINS) {
      centerHue[i] = (centerHue[i] / globalDenom) * 3.0
    }

    // Spatial 2x2 edge-gradient descriptor (12 dims)
    val edgeCounts = IntArray(4)
    for (gy in 0 until GRID_SIZE - 1) {
      val qy = if (gy < GRID_SIZE / 2) 0 else 1
      for (gx in 0 until GRID_SIZE - 1) {
        val qx = if (gx < GRID_SIZE / 2) 0 else 1
        val qIdx = qy * 2 + qx
        val c = luma[gy * GRID_SIZE + gx]
        val dx = abs(luma[gy * GRID_SIZE + (gx + 1)] - c)
        val dy = abs(luma[(gy + 1) * GRID_SIZE + gx] - c)
        val mag = sqrt(dx * dx + dy * dy)
        val eBase = qIdx * 3
        edgeFeatures[eBase] += dx
        edgeFeatures[eBase + 1] += dy
        edgeFeatures[eBase + 2] += mag
        edgeCounts[qIdx]++
      }
    }
    for (q in 0 until 4) {
      val cnt = max(1, edgeCounts[q]).toDouble()
      val eBase = q * 3
      edgeFeatures[eBase] = (edgeFeatures[eBase] / cnt) * 1.4
      edgeFeatures[eBase + 1] = (edgeFeatures[eBase + 1] / cnt) * 1.4
      edgeFeatures[eBase + 2] = (edgeFeatures[eBase + 2] / cnt) * 1.4
    }

    val combined = DoubleArray(VECTOR_DIM)
    System.arraycopy(quadFeatures, 0, combined, 0, 72)
    System.arraycopy(centerHue, 0, combined, 72, 12)
    System.arraycopy(edgeFeatures, 0, combined, 84, 12)
    return normalizeL2(combined)
  }

  fun extractFromBitmap(bitmap: Bitmap): List<Double> {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return List(VECTOR_DIM) { 0.0 }
    val scaled = if (w > 128 || h > 128) {
      val scale = 128f / max(w, h).toFloat()
      val tw = max(1, (w * scale).toInt())
      val th = max(1, (h * scale).toInt())
      Bitmap.createScaledBitmap(bitmap, tw, th, true)
    } else {
      bitmap
    }
    return try {
      val sw = scaled.width
      val sh = scaled.height
      val pixels = IntArray(sw * sh)
      scaled.getPixels(pixels, 0, sw, 0, 0, sw, sh)
      extractFromRgbPixels(sw, sh, pixels)
    } finally {
      if (scaled !== bitmap && !scaled.isRecycled) {
        scaled.recycle()
      }
    }
  }

  fun extractFromJpegBytes(jpegBytes: ByteArray): List<Double>? {
    if (jpegBytes.isEmpty()) return null
    return runCatching {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
      val maxDim = max(bounds.outWidth, bounds.outHeight)
      var sample = 1
      while (maxDim / sample > 256) {
        sample *= 2
      }
      val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts) ?: return@runCatching null
      try {
        extractFromBitmap(bmp)
      } finally {
        if (!bmp.isRecycled) bmp.recycle()
      }
    }.getOrNull()
  }

  fun cosineSimilarity(a: List<Double>, b: List<Double>): Double {
    if (a.isEmpty() || a.size != b.size) return 0.0
    var dot = 0.0
    var na = 0.0
    var nb = 0.0
    for (i in a.indices) {
      dot += a[i] * b[i]
      na += a[i] * a[i]
      nb += b[i] * b[i]
    }
    if (na <= 1e-12 || nb <= 1e-12) return 0.0
    return (dot / (sqrt(na) * sqrt(nb))).coerceIn(-1.0, 1.0)
  }

  internal fun rgbToHsv(r: Double, g: Double, b: Double): Triple<Double, Double, Double> {
    val maxC = max(r, max(g, b))
    val minC = min(r, min(g, b))
    val delta = maxC - minC

    val h = when {
      delta <= 1e-9 -> 0.0
      maxC == r -> 60.0 * (((g - b) / delta) % 6.0)
      maxC == g -> 60.0 * (((b - r) / delta) + 2.0)
      else -> 60.0 * (((r - g) / delta) + 4.0)
    }
    val hWrapped = if (h < 0.0) h + 360.0 else h
    val s = if (maxC <= 1e-9) 0.0 else delta / maxC
    return Triple(hWrapped, s, maxC)
  }

  private fun normalizeL2(vec: DoubleArray): List<Double> {
    var sumSq = 0.0
    for (v in vec) sumSq += v * v
    val norm = sqrt(sumSq)
    if (norm <= 1e-12) return List(vec.size) { 0.0 }
    return List(vec.size) { vec[it] / norm }
  }
}

/**
 * Offline visual object recognizer and deterministic Bambu Lab A1 3D-printed play-token detector.
 */
class VisualObjectRecognizer {
  fun matchObject(
    queryVector: List<Double>,
    storedProfiles: List<ObjectVisualProfile>,
    threshold: Double = 0.72,
    minMargin: Double = 0.04,
  ): ObjectMatchResult {
    if (queryVector.isEmpty()) {
      return ObjectMatchResult(
        matched = false,
        detail = "Kein gültiger Objekt-Merkmalsvektor vorhanden.",
      )
    }
    if (storedProfiles.isEmpty()) {
      return ObjectMatchResult(
        matched = false,
        detail = "Noch keine Gegenstände visuell eingelernt.",
      )
    }

    val ranked = storedProfiles
      .filter { it.vector.size == queryVector.size }
      .map { profile ->
        profile to VisualObjectFeatureExtractor.cosineSimilarity(queryVector, profile.vector)
      }
      .sortedByDescending { it.second }

    if (ranked.isEmpty()) {
      return ObjectMatchResult(
        matched = false,
        detail = "Keine kompatiblen Objektprofile (${queryVector.size}D) gefunden.",
      )
    }

    val (bestProfile, bestScore) = ranked[0]
    if (bestScore < threshold) {
      return ObjectMatchResult(
        matched = false,
        objectId = null,
        label = null,
        score = bestScore,
        detail = "Unbekannter Gegenstand (beste Ähnlichkeit ${(bestScore * 100).toInt()} %, Schwelle ${(threshold * 100).toInt()} %).",
      )
    }

    if (ranked.size >= 2 && (bestScore - ranked[1].second) < minMargin) {
      return ObjectMatchResult(
        matched = false,
        objectId = null,
        label = null,
        score = bestScore,
        detail = "Unsicher zwischen ${bestProfile.label} (${(bestScore * 100).toInt()} %) und ${ranked[1].first.label} (${(ranked[1].second * 100).toInt()} %).",
      )
    }

    return ObjectMatchResult(
      matched = true,
      objectId = bestProfile.objectId,
      label = bestProfile.label,
      score = bestScore,
      detail = "Erkannt: ${bestProfile.label} (${(bestScore * 100).toInt()} % lokal, ohne Cloud).",
    )
  }

  /**
   * Deterministic HSV detector for the 4 Bambu Lab A1 3D-printed play tokens:
   * `red_cube`, `blue_cup`, `yellow_star`, `green_ring`.
   * Reports honest confidence scores and never guesses on neutral/cluttered scenes.
   */
  fun detectPrintableToyToken(width: Int, height: Int, argb: IntArray): ToyTokenDetection {
    if (width <= 0 || height <= 0 || argb.size < width * height) {
      return ToyTokenDetection(
        detected = false,
        detail = "Ungültiges Kamerabild für Spielstein-Erkennung.",
      )
    }

    val sampleGrid = 48
    val counts = IntArray(4) // 0=red_cube, 1=blue_cup, 2=yellow_star, 3=green_ring
    val satSums = DoubleArray(4)
    val centerCounts = IntArray(4)
    var totalSamples = 0
    var totalColored = 0

    for (gy in 0 until sampleGrid) {
      val sy = min(height - 1, ((gy + 0.5) * height / sampleGrid).toInt())
      val inCenterY = gy in (sampleGrid / 6) until (sampleGrid * 5 / 6)
      for (gx in 0 until sampleGrid) {
        val sx = min(width - 1, ((gx + 0.5) * width / sampleGrid).toInt())
        val inCenter = inCenterY && (gx in (sampleGrid / 6) until (sampleGrid * 5 / 6))
        totalSamples++

        val pixel = argb[sy * width + sx]
        val r = ((pixel shr 16) and 0xFF) / 255.0
        val g = ((pixel shr 8) and 0xFF) / 255.0
        val b = (pixel and 0xFF) / 255.0

        val (h, s, v) = VisualObjectFeatureExtractor.rgbToHsv(r, g, b)
        if (s < 0.35 || v < 0.20) continue

        totalColored++
        val bucket = when {
          h < 18.0 || h >= 340.0 -> 0 // red_cube
          h in 195.0..255.0 -> 1      // blue_cup
          h in 42.0..75.0 -> 2        // yellow_star
          h in 85.0..165.0 -> 3       // green_ring
          else -> -1
        }
        if (bucket >= 0) {
          counts[bucket]++
          satSums[bucket] += s
          if (inCenter) centerCounts[bucket]++
        }
      }
    }

    var bestIdx = 0
    for (i in 1 until 4) {
      if (counts[i] > counts[bestIdx]) bestIdx = i
    }

    val bestCount = counts[bestIdx]
    if (bestCount == 0 || totalSamples == 0) {
      return ToyTokenDetection(
        detected = false,
        confidence = 0f,
        coverageRatio = 0f,
        detail = "Kein farbiger 3D-Spielstein im Bild erkannt.",
      )
    }

    val coverage = bestCount.toFloat() / totalSamples.toFloat()
    val purity = bestCount.toFloat() / max(1, totalColored).toFloat()
    val meanSat = (satSums[bestIdx] / bestCount.toDouble()).toFloat().coerceIn(0f, 1f)
    val centerFraction = centerCounts[bestIdx].toFloat() / bestCount.toFloat()

    // Honest confidence combining area coverage, color purity, saturation, and framing
    val coverageScore = (coverage / 0.22f).coerceIn(0f, 1f)
    val rawConfidence = (0.40f * coverageScore + 0.35f * purity + 0.15f * meanSat + 0.10f * centerFraction)
      .coerceIn(0f, 0.98f)

    val token = when (bestIdx) {
      0 -> PrintableToyToken.RED_CUBE
      1 -> PrintableToyToken.BLUE_CUP
      2 -> PrintableToyToken.YELLOW_STAR
      else -> PrintableToyToken.GREEN_RING
    }

    if (coverage < 0.06f || purity < 0.55f || rawConfidence < 0.45f) {
      return ToyTokenDetection(
        detected = false,
        tokenId = null,
        token = null,
        confidence = rawConfidence,
        coverageRatio = coverage,
        detail = "Kein eindeutiger 3D-Spielstein erkannt (Fläche ${(coverage * 100).toInt()} %, Reinheit ${(purity * 100).toInt()} %).",
      )
    }

    return ToyTokenDetection(
      detected = true,
      tokenId = token.id,
      token = token,
      confidence = rawConfidence,
      coverageRatio = coverage,
      detail = "3D-Spielstein erkannt: ${token.labelDe} (${(rawConfidence * 100).toInt()} % sicher).",
    )
  }

  fun detectPrintableToyTokenFromJpeg(jpegBytes: ByteArray): ToyTokenDetection {
    if (jpegBytes.isEmpty()) {
      return ToyTokenDetection(detected = false, detail = "Leeres Kamerabild.")
    }
    return runCatching {
      val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)
      val maxDim = max(bounds.outWidth, bounds.outHeight)
      var sample = 1
      while (maxDim / sample > 256) sample *= 2
      val opts = BitmapFactory.Options().apply {
        inSampleSize = sample
        inPreferredConfig = Bitmap.Config.ARGB_8888
      }
      val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
        ?: return@runCatching ToyTokenDetection(detected = false, detail = "JPEG konnte nicht dekodiert werden.")
      try {
        val w = bmp.width
        val h = bmp.height
        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)
        detectPrintableToyToken(w, h, pixels)
      } finally {
        if (!bmp.isRecycled) bmp.recycle()
      }
    }.getOrElse {
      ToyTokenDetection(detected = false, detail = "Fehler bei lokaler Spielstein-Erkennung.")
    }
  }
}

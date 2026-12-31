package org.microduck.companion.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class FaceBoxHint(
  val centerX: Float, // 0..1 (0 = left, 1 = right)
  val centerY: Float, // 0..1 (0 = top, 1 = bottom)
  val widthRatio: Float, // 0..1
)

data class FaceMatchResult(
  val status: String, // "recognized" | "uncertain" | "unknown" | "no_face" | "disabled"
  val personName: String? = null,
  val recognizedNames: List<String> = emptyList(),
  val score: Double = 0.0,
  val detail: String = "",
)

data class FaceTrainingBatchResult(
  val ok: Boolean,
  val photosProcessed: Int,
  val facesExtracted: Int,
  val vectors: List<List<Double>>,
  val detail: String,
)

/**
 * Face descriptor & matching math shared between Android & Windows:
 *  - Primary neural model: OpenCV Zoo SFace 128-D (sface-128d-v1) via ONNX Runtime
 *    with exact 2D Umeyama 5-point similarity alignment to the 112x112 ArcFace template.
 *  - Fallback lightweight 128-D patch descriptor (used only in pure JVM tests without ONNX).
 */
object FaceDescriptorCodec {
  const val VECTOR_DIM = 128
  const val PATCH_SIZE = 32

  // Standard 112x112 ArcFace / OpenCV SFace 5-point template (image-left eye first!)
  val ARCFACE_DST_112: Array<FloatArray> = arrayOf(
    floatArrayOf(38.2946f, 51.6963f),
    floatArrayOf(73.5318f, 51.5014f),
    floatArrayOf(56.0252f, 71.7366f),
    floatArrayOf(41.5493f, 92.3655f),
    floatArrayOf(70.7299f, 92.2041f),
  )

  /**
   * Closed-form 2D similarity transform (scale + rotation + translation) mapping src5 -> dst5.
   * Returns 6 affine elements [a, -b, tx, b, a, ty] suitable for android.graphics.Matrix.
   */
  fun estimateSimilarity2D(src: Array<FloatArray>, dst: Array<FloatArray> = ARCFACE_DST_112): FloatArray {
    val n = src.size.toDouble()
    var smx = 0.0; var smy = 0.0; var dmx = 0.0; var dmy = 0.0
    for (i in src.indices) {
      smx += src[i][0]; smy += src[i][1]
      dmx += dst[i][0]; dmy += dst[i][1]
    }
    smx /= n; smy /= n; dmx /= n; dmy /= n

    var varSrc = 0.0
    var numA = 0.0
    var numB = 0.0
    for (i in src.indices) {
      val sx = src[i][0] - smx
      val sy = src[i][1] - smy
      val dx = dst[i][0] - dmx
      val dy = dst[i][1] - dmy
      varSrc += sx * sx + sy * sy
      numA += sx * dx + sy * dy
      numB += sx * dy - sy * dx
    }
    val denom = max(1e-9, varSrc)
    val a = numA / denom
    val b = numB / denom
    val tx = dmx - (a * smx - b * smy)
    val ty = dmy - (b * smx + a * smy)
    return floatArrayOf(a.toFloat(), (-b).toFloat(), tx.toFloat(), b.toFloat(), a.toFloat(), ty.toFloat(), 0f, 0f, 1f)
  }

  /** Official SFace 128-D cosine matcher (centroid + top-3 blend, identical to Windows neural_face.py). */
  fun matchSface(
    query: List<Double>,
    profiles: List<Pair<String, List<List<Double>>>>,
    enabled: Boolean,
    guestMode: Boolean,
    threshold: Double = 0.363,
    margin: Double = 0.06,
  ): FaceMatchResult {
    if (!enabled || guestMode) {
      return FaceMatchResult("disabled", null, emptyList(), 0.0, "Personenerkennung ist aus oder Gastmodus aktiv.")
    }
    if (profiles.isEmpty()) {
      return FaceMatchResult("unknown", null, emptyList(), 0.0, "Noch keine vertrauten Personen eingelernt.")
    }
    val qNorm = normalizeL2(query)
    val ranked = profiles.mapNotNull { (name, vecs) ->
      val compat = vecs.filter { it.size == qNorm.size }.map { normalizeL2(it) }
      if (compat.isEmpty()) null
      else {
        val sims = compat.map { dot(qNorm, it) }.sortedDescending()
        val topK = sims.take(min(3, sims.size)).average()
        val centroid = DoubleArray(qNorm.size)
        for (v in compat) for (i in centroid.indices) centroid[i] += v[i]
        val cNorm = normalizeL2(centroid.toList())
        val cSim = dot(qNorm, cNorm)
        val blended = 0.55 * topK + 0.45 * cSim
        name to blended
      }
    }.sortedByDescending { it.second }

    if (ranked.isEmpty() || ranked[0].second < threshold) {
      val topScore = ranked.firstOrNull()?.second ?: 0.0
      return FaceMatchResult(
        status = "unknown",
        personName = null,
        recognizedNames = emptyList(),
        score = topScore,
        detail = "Unbekannte Person (Ähnlichkeit ${(topScore * 100).toInt()} %, Schwelle ${(threshold * 100).toInt()} %).",
      )
    }
    if (ranked.size >= 2 && (ranked[0].second - ranked[1].second) < margin) {
      return FaceMatchResult(
        status = "uncertain",
        personName = null,
        recognizedNames = emptyList(),
        score = ranked[0].second,
        detail = "Unsicher zwischen ${ranked[0].first} (${(ranked[0].second * 100).toInt()} %) und ${ranked[1].first} (${(ranked[1].second * 100).toInt()} %).",
      )
    }
    return FaceMatchResult(
      status = "recognized",
      personName = ranked[0].first,
      recognizedNames = listOf(ranked[0].first),
      score = ranked[0].second,
      detail = "Erkannt: ${ranked[0].first} (${(ranked[0].second * 100).toInt()} % SFace-128D lokal, ohne Cloud).",
    )
  }

  /** Removes accidental outlier faces (e.g., second person in a group photo) during enrollment. */
  fun pruneEnrollmentVectors(vectors: List<List<Double>>, minConsensus: Double = 0.25): List<List<Double>> {
    if (vectors.size <= 2) return vectors
    val normed = vectors.map { normalizeL2(it) }
    var bestIdx = 0
    var bestMedian = Double.NEGATIVE_INFINITY
    for (i in normed.indices) {
      val sims = normed.map { dot(normed[i], it) }.sorted()
      val med = sims[sims.size / 2]
      if (med > bestMedian) {
        bestMedian = med
        bestIdx = i
      }
    }
    val medoid = normed[bestIdx]
    val kept = vectors.indices.filter { dot(normed[it], medoid) >= minConsensus }.map { vectors[it] }
    return kept.ifEmpty { vectors }
  }

  fun normalizeL2(v: List<Double>): List<Double> {
    var sumSq = 0.0
    for (x in v) sumSq += x * x
    val n = sqrt(sumSq)
    return if (n > 1e-9) v.map { it / n } else v
  }

  private fun dot(a: List<Double>, b: List<Double>): Double {
    var s = 0.0
    for (i in a.indices) s += a[i] * b[i]
    return s
  }

  // Lightweight deterministic fallback descriptor (kept for offline JVM unit tests)
  fun extractFromRgbPatch32(
    rgb: IntArray,
    landmarkRatios: DoubleArray = DoubleArray(8),
  ): List<Double> {
    require(rgb.size == PATCH_SIZE * PATCH_SIZE * 3) { "Erwartet 32x32x3 RGB Patch." }
    val luma = DoubleArray(PATCH_SIZE * PATCH_SIZE)
    val rArr = DoubleArray(PATCH_SIZE * PATCH_SIZE)
    val gArr = DoubleArray(PATCH_SIZE * PATCH_SIZE)
    val bArr = DoubleArray(PATCH_SIZE * PATCH_SIZE)

    var meanLuma = 0.0
    for (i in 0 until PATCH_SIZE * PATCH_SIZE) {
      val r = rgb[i * 3] / 255.0
      val g = rgb[i * 3 + 1] / 255.0
      val b = rgb[i * 3 + 2] / 255.0
      rArr[i] = r; gArr[i] = g; bArr[i] = b
      val y = 0.299 * r + 0.587 * g + 0.114 * b
      luma[i] = y; meanLuma += y
    }
    meanLuma /= (PATCH_SIZE * PATCH_SIZE)
    var varSum = 0.0
    for (y in luma) varSum += (y - meanLuma) * (y - meanLuma)
    val stdLuma = max(0.05, sqrt(varSum / (PATCH_SIZE * PATCH_SIZE)))
    val normLuma = DoubleArray(PATCH_SIZE * PATCH_SIZE) { (luma[it] - meanLuma) / stdLuma }

    val feat = DoubleArray(VECTOR_DIM)
    var pos = 0
    for (by in 0 until 8) {
      for (bx in 0 until 8) {
        var sum = 0.0
        for (dy in 0 until 4) for (dx in 0 until 4) sum += normLuma[(by * 4 + dy) * PATCH_SIZE + (bx * 4 + dx)]
        feat[pos++] = (sum / 16.0) * 0.85
      }
    }
    for (by in 0 until 4) {
      for (bx in 0 until 4) {
        var gxSum = 0.0; var gySum = 0.0; var cnt = 0
        for (dy in 0 until 8) {
          val y = by * 8 + dy
          for (dx in 0 until 8) {
            val x = bx * 8 + dx
            if (x + 1 < PATCH_SIZE && y + 1 < PATCH_SIZE) {
              val c = normLuma[y * PATCH_SIZE + x]
              gxSum += abs(normLuma[y * PATCH_SIZE + (x + 1)] - c)
              gySum += abs(normLuma[(y + 1) * PATCH_SIZE + x] - c)
              cnt++
            }
          }
        }
        val denom = max(1, cnt).toDouble()
        feat[pos++] = (gxSum / denom) * 0.7
        feat[pos++] = (gySum / denom) * 0.7
      }
    }
    for (zy in 0 until 4) {
      for (zx in 0 until 2) {
        var rg = 0.0; var byc = 0.0; var lMean = 0.0; var cnt = 0
        for (dy in 0 until 8) {
          val y = zy * 8 + dy
          for (dx in 0 until 16) {
            val x = zx * 16 + dx
            val idx = y * PATCH_SIZE + x
            rg += (rArr[idx] - gArr[idx])
            byc += (bArr[idx] - 0.5 * (rArr[idx] + gArr[idx]))
            lMean += luma[idx] - meanLuma
            cnt++
          }
        }
        val d = max(1, cnt).toDouble()
        feat[pos++] = (rg / d) * 2.2
        feat[pos++] = (byc / d) * 2.2
        feat[pos++] = (lMean / d) * 1.1
      }
    }
    for (i in 0 until 8) feat[pos++] = landmarkRatios.getOrElse(i) { 0.0 } * 1.2
    return normalizeL2(feat.toList())
  }

  fun match(
    query: List<Double>,
    profiles: List<Pair<String, List<List<Double>>>>,
    enabled: Boolean,
    guestMode: Boolean,
    threshold: Double = 0.76,
    margin: Double = 0.04,
  ): FaceMatchResult = matchSface(query, profiles, enabled, guestMode, threshold, margin)
}

/**
 * On-device ML Kit 5-point Face Detector + OpenCV Zoo SFace 128-D ONNX Runtime recognizer.
 * Automatically handles EXIF rotation via ImageDecoder, processes strictly in RAM, and
 * immediately recycles all Bitmaps.
 */
class LocalFaceRecognizer(private val context: Context) {
  companion object {
    const val SFACE_ASSET = "face_recognition_sface_2021dec.onnx"
  }

  private val detector by lazy {
    val opts = FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
      .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
      .setMinFaceSize(0.04f)
      .build()
    FaceDetection.getClient(opts)
  }

  private val sessionLock = Any()
  @Volatile private var ortEnv: OrtEnvironment? = null
  @Volatile private var sfaceSession: OrtSession? = null

  private fun ensureSfaceSession(): OrtSession? {
    sfaceSession?.let { return it }
    return synchronized(sessionLock) {
      sfaceSession?.let { return@synchronized it }
      try {
        val modelDir = File(context.filesDir, "face_models").apply { mkdirs() }
        val modelFile = File(modelDir, SFACE_ASSET)
        if (!modelFile.exists() || modelFile.length() == 0L) {
          val tmpFile = File(modelDir, "$SFACE_ASSET.tmp")
          try {
            context.assets.open(SFACE_ASSET).use { inp ->
              tmpFile.outputStream().use { out -> inp.copyTo(out, 256 * 1024) }
            }
            if (modelFile.exists()) modelFile.delete()
            if (!tmpFile.renameTo(modelFile)) {
              tmpFile.copyTo(modelFile, overwrite = true)
              tmpFile.delete()
            }
          } catch (t: Throwable) {
            tmpFile.delete()
            throw t
          }
        }
        val env = OrtEnvironment.getEnvironment()
        ortEnv = env
        val sess = OrtSession.SessionOptions().use { opts ->
          opts.setIntraOpNumThreads(4)
          env.createSession(modelFile.absolutePath, opts)
        }
        sfaceSession = sess
        sess
      } catch (_: Throwable) {
        null
      }
    }
  }

  fun isSfaceReady(): Boolean = ensureSfaceSession() != null

  suspend fun extractVectorsFromUris(uris: List<Uri>): FaceTrainingBatchResult = withContext(Dispatchers.IO) {
    val singleFaceVectors = mutableListOf<List<Double>>()
    val fallbackVectors = mutableListOf<List<Double>>()
    var processed = 0
    var skippedMulti = 0
    for (uri in uris) {
      processed++
      val faces = extractAllVectorsFromUri(uri)
      if (faces.size == 1) {
        singleFaceVectors.add(faces[0])
      } else if (faces.size > 1) {
        skippedMulti++
        fallbackVectors.add(faces[0])
      }
    }
    val chosen = if (singleFaceVectors.isNotEmpty()) singleFaceVectors else fallbackVectors
    val pruned = FaceDescriptorCodec.pruneEnrollmentVectors(chosen)
    if (pruned.isEmpty()) {
      FaceTrainingBatchResult(
        ok = false,
        photosProcessed = processed,
        facesExtracted = 0,
        vectors = emptyList(),
        detail = "Auf $processed Foto(s) wurde kein klares Gesicht erkannt.",
      )
    } else {
      val extra = if (skippedMulti > 0 && singleFaceVectors.isNotEmpty()) " ($skippedMulti Gruppenfoto(s) übersprungen)" else ""
      FaceTrainingBatchResult(
        ok = true,
        photosProcessed = processed,
        facesExtracted = pruned.size,
        vectors = pruned,
        detail = "${pruned.size} von $processed Foto(s) per SFace-128D lokal eingelernt$extra (Rohfotos im RAM verworfen).",
      )
    }
  }

  /** Fast ML Kit face bounding-box center detector (~25 ms) for active head gaze tracking toward the user's face. */
  suspend fun detectLargestFaceBox(jpegBytes: ByteArray): FaceBoxHint? = withContext(Dispatchers.IO) {
    val bmp = android.graphics.BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return@withContext null
    try {
      val faces = detectFaces(bmp).sortedByDescending { it.boundingBox.width() * it.boundingBox.height() }
      val f = faces.firstOrNull() ?: return@withContext null
      val w = max(1f, bmp.width.toFloat())
      val h = max(1f, bmp.height.toFloat())
      val box = f.boundingBox
      FaceBoxHint(
        centerX = (box.exactCenterX() / w).coerceIn(0f, 1f),
        centerY = (box.exactCenterY() / h).coerceIn(0f, 1f),
        widthRatio = (box.width().toFloat() / w).coerceIn(0f, 1f),
      )
    } finally {
      if (!bmp.isRecycled) bmp.recycle()
    }
  }

  suspend fun recognizeFromJpegBytes(
    jpegBytes: ByteArray,
    profiles: List<Pair<String, List<List<Double>>>>,
    enabled: Boolean,
    guestMode: Boolean,
  ): FaceMatchResult = withContext(Dispatchers.IO) {
    if (!enabled || guestMode) {
      return@withContext FaceMatchResult("disabled", null, emptyList(), 0.0, "Personenerkennung ist aus oder Gastmodus aktiv.")
    }
    val bmp = android.graphics.BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)
      ?: return@withContext FaceMatchResult("no_face", null, emptyList(), 0.0, "Kamerabild konnte nicht dekodiert werden.")
    try {
      var vecs = extractAllVectorsFromBitmap(bmp)
      // Fallback: try 90°/270°/180° rotations in case duck head is tilted or camera mount rotation was delayed
      if (vecs.isEmpty()) {
        for (deg in listOf(90f, 270f, 180f)) {
          val rot = rotateBitmap(bmp, deg)
          try {
            val cand = extractAllVectorsFromBitmap(rot)
            if (cand.isNotEmpty()) {
              vecs = cand
              break
            }
          } finally {
            if (!rot.isRecycled) rot.recycle()
          }
        }
      }
      // Tolerant threshold (0.27, margin 0.045) for Microduck's low wide-angle upward camera perspective
      matchExtractedVectors(vecs, profiles, threshold = 0.27, margin = 0.045)
    } finally {
      if (!bmp.isRecycled) bmp.recycle()
    }
  }

  private fun rotateBitmap(src: Bitmap, degrees: Float): Bitmap {
    val m = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
  }

  private fun matchExtractedVectors(
    vecs: List<List<Double>>,
    profiles: List<Pair<String, List<List<Double>>>>,
    threshold: Double = 0.34,
    margin: Double = 0.05,
  ): FaceMatchResult {
    if (vecs.isEmpty()) {
      return FaceMatchResult("no_face", null, emptyList(), 0.0, "Kein Gesicht im Kamerabild erkannt (schau kurz Richtung Enten-Kamera).")
    }
    val results = vecs.map { FaceDescriptorCodec.matchSface(it, profiles, enabled = true, guestMode = false, threshold = threshold, margin = margin) }
    val recognized = results.filter { it.status == "recognized" && it.personName != null }
    val unknownCount = results.count { it.status != "recognized" }
    return if (recognized.isNotEmpty()) {
      val names = recognized.mapNotNull { it.personName }.distinct()
      val parts = recognized.map { "${it.personName} (${(it.score * 100).toInt()} %)" }.toMutableList()
      if (unknownCount > 0) parts.add("$unknownCount unbekannte Person(en)")
      FaceMatchResult(
        status = "recognized",
        personName = names.first(),
        recognizedNames = names,
        score = recognized.maxOf { it.score },
        detail = "Erkannt: ${parts.joinToString(", ")} · SFace-128D lokal",
      )
    } else {
      results.first()
    }
  }

  suspend fun recognizeFromUri(
    uri: Uri,
    profiles: List<Pair<String, List<List<Double>>>>,
    enabled: Boolean,
    guestMode: Boolean,
  ): FaceMatchResult = withContext(Dispatchers.IO) {
    if (!enabled || guestMode) {
      return@withContext FaceMatchResult("disabled", null, emptyList(), 0.0, "Personenerkennung ist aus oder Gastmodus aktiv.")
    }
    val vecs = extractAllVectorsFromUri(uri)
    matchExtractedVectors(vecs, profiles)
  }

  /** Extracts SFace-128D vectors for ALL detected faces in a Bitmap (used by URI loader & instrumented tests). */
  suspend fun extractAllVectorsFromBitmap(bmp: Bitmap): List<List<Double>> = withContext(Dispatchers.IO) {
    val faces = detectFaces(bmp).sortedByDescending { it.boundingBox.width() * it.boundingBox.height() }
    val sess = ensureSfaceSession()
    val env = ortEnv
    faces.mapNotNull { face ->
      if (sess != null && env != null) {
        embedFaceSface(bmp, face, env, sess)
      } else {
        null
      }
    }
  }

  private suspend fun extractAllVectorsFromUri(uri: Uri): List<List<Double>> {
    val bmp = decodeBitmapWithExif(uri, maxDim = 1024) ?: return emptyList()
    return try {
      extractAllVectorsFromBitmap(bmp)
    } finally {
      if (!bmp.isRecycled) bmp.recycle()
    }
  }

  private fun embedFaceSface(src: Bitmap, face: Face, env: OrtEnvironment, session: OrtSession): List<Double> {
    val landmarks5 = extractFiveLandmarks(face)
    val aligned = alignFace112(src, landmarks5)
    try {
      val pixels = IntArray(112 * 112)
      aligned.getPixels(pixels, 0, 112, 0, 0, 112, 112)
      val plane = 112 * 112
      val chw = FloatArray(3 * plane)
      // SFace expects BGR 0..255 float32 NCHW
      for (i in 0 until plane) {
        val c = pixels[i]
        val r = ((c shr 16) and 0xFF).toFloat()
        val g = ((c shr 8) and 0xFF).toFloat()
        val b = (c and 0xFF).toFloat()
        chw[i] = b
        chw[plane + i] = g
        chw[2 * plane + i] = r
      }
      val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(chw), longArrayOf(1, 3, 112, 112))
      tensor.use { t ->
        session.run(mapOf("data" to t)).use { res ->
          @Suppress("UNCHECKED_CAST")
          val out = (res[0].value as Array<FloatArray>)[0]
          return FaceDescriptorCodec.normalizeL2(out.map { it.toDouble() })
        }
      }
    } finally {
      if (!aligned.isRecycled) aligned.recycle()
    }
  }

  private fun extractFiveLandmarks(face: Face): Array<FloatArray> {
    val b: Rect = face.boundingBox
    val w = max(1f, b.width().toFloat())
    val h = max(1f, b.height().toFloat())

    val eyeA = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position
    val eyeB = face.getLandmark(FaceLandmark.LEFT_EYE)?.position
    val (imgLeftEye, imgRightEye) = if (eyeA != null && eyeB != null) {
      if (eyeA.x <= eyeB.x) eyeA to eyeB else eyeB to eyeA
    } else {
      PointF(b.left + 0.34f * w, b.top + 0.38f * h) to PointF(b.left + 0.66f * w, b.top + 0.38f * h)
    }

    val nose = face.getLandmark(FaceLandmark.NOSE_BASE)?.position
      ?: PointF(b.left + 0.50f * w, b.top + 0.56f * h)

    val mouthA = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position
    val mouthB = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position
    val (imgLeftMouth, imgRightMouth) = if (mouthA != null && mouthB != null) {
      if (mouthA.x <= mouthB.x) mouthA to mouthB else mouthB to mouthA
    } else {
      PointF(b.left + 0.37f * w, b.top + 0.76f * h) to PointF(b.left + 0.63f * w, b.top + 0.76f * h)
    }

    return arrayOf(
      floatArrayOf(imgLeftEye.x, imgLeftEye.y),
      floatArrayOf(imgRightEye.x, imgRightEye.y),
      floatArrayOf(nose.x, nose.y),
      floatArrayOf(imgLeftMouth.x, imgLeftMouth.y),
      floatArrayOf(imgRightMouth.x, imgRightMouth.y),
    )
  }

  private fun alignFace112(src: Bitmap, landmarks5: Array<FloatArray>): Bitmap {
    val vals = FaceDescriptorCodec.estimateSimilarity2D(landmarks5)
    val matrix = Matrix().apply { setValues(vals) }
    val out = Bitmap.createBitmap(112, 112, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    canvas.drawBitmap(src, matrix, paint)
    return out
  }

  private suspend fun detectFaces(bmp: Bitmap): List<Face> {
    val def = CompletableDeferred<List<Face>>()
    val img = InputImage.fromBitmap(bmp, 0)
    detector.process(img)
      .addOnSuccessListener { def.complete(it) }
      .addOnFailureListener { def.complete(emptyList()) }
    return def.await()
  }

  private fun decodeBitmapWithExif(uri: Uri, maxDim: Int): Bitmap? {
    return try {
      val src = ImageDecoder.createSource(context.contentResolver, uri)
      ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val w = info.size.width
        val h = info.size.height
        val longest = max(w, h)
        if (longest > maxDim) {
          val scale = maxDim.toFloat() / longest.toFloat()
          decoder.setTargetSize(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()))
        }
      }
    } catch (_: Throwable) {
      null
    }
  }

  fun close() = synchronized(sessionLock) {
    try {
      detector.close()
    } catch (_: Exception) {
    }
    try {
      sfaceSession?.close()
    } catch (_: Exception) {
    }
    sfaceSession = null
  }
}

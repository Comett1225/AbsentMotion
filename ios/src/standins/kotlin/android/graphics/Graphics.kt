@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package android.graphics

import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionarySetValue
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberIntType
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGBlendMode
import platform.CoreGraphics.CGColorSpaceCreateWithName
import platform.CoreGraphics.CGColorSpaceRelease
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGContextRelease
import platform.CoreGraphics.CGContextSetBlendMode
import platform.CoreGraphics.CGContextSetInterpolationQuality
import platform.CoreGraphics.CGImageAlphaInfo
import platform.CoreGraphics.CGImageGetHeight
import platform.CoreGraphics.CGImageGetWidth
import platform.CoreGraphics.CGImageRef
import platform.CoreGraphics.CGImageRelease
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.kCGBitmapByteOrder32Little
import platform.CoreGraphics.kCGColorSpaceSRGB
import platform.CoreGraphics.kCGInterpolationHigh
import platform.ImageIO.CGImageSourceCreateThumbnailAtIndex
import platform.ImageIO.CGImageSourceCreateWithData
import platform.ImageIO.kCGImageSourceCreateThumbnailFromImageAlways
import platform.ImageIO.kCGImageSourceCreateThumbnailWithTransform
import platform.ImageIO.kCGImageSourceShouldCache
import platform.ImageIO.kCGImageSourceThumbnailMaxPixelSize
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skia.Surface

class Bitmap(val width: Int, val height: Int, internal val pixels: IntArray = IntArray(width * height)) {
    constructor(skia: org.jetbrains.skia.Bitmap) : this(skia.width, skia.height, argbOf(skia))
    constructor(image: java.awt.image.BufferedImage) : this(image.width, image.height, image.argbData.copyOf())
    var isPremultiplied = true
    val isMutable: Boolean get() = true
    fun hasAlpha(): Boolean = true
    fun setHasAlpha(on: Boolean) {}
    var density: Int = 160
    var isRecycled = false; private set
    val config: Config get() = Config.ARGB_8888
    val byteCount: Int get() = width * height * 4
    val allocationByteCount: Int get() = byteCount
    fun recycle() { isRecycled = true }
    fun getPixel(x: Int, y: Int): Int = pixels[y * width + x]
    fun setPixel(x: Int, y: Int, c: Int) { pixels[y * width + x] = c }
    fun getPixels(out: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) { for (r in 0 until h) pixels.copyInto(out, offset + r * stride, (y + r) * width + x, (y + r) * width + x + w) }
    fun setPixels(src: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) { for (r in 0 until h) src.copyInto(pixels, (y + r) * width + x, offset + r * stride, offset + r * stride + w) }
    fun copyPixelsFromBuffer(buffer: ByteBuffer) {
        for (i in pixels.indices) {
            val r = buffer.get().toInt() and 255; val g = buffer.get().toInt() and 255; val b = buffer.get().toInt() and 255; val a = buffer.get().toInt() and 255
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }
    fun copyPixelsToBuffer(buffer: ByteBuffer) {
        for (c in pixels) { buffer.put((c shr 16).toByte()); buffer.put((c shr 8).toByte()); buffer.put(c.toByte()); buffer.put((c ushr 24).toByte()) }
    }
    internal fun toSkia(): org.jetbrains.skia.Bitmap = org.jetbrains.skia.Bitmap().also { b ->
        b.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
        if (pixels.isNotEmpty() && pixels.size >= width * height) pixels.pixmap(width, height) { src -> b.peekPixels()?.use { src.readPixels(it) } }
        b.setImmutable()
    }
    val image: org.jetbrains.skia.Image get() = toSkia().use { org.jetbrains.skia.Image.makeFromBitmap(it) }
    fun compress(format: CompressFormat, quality: Int, out: OutputStream): Boolean {
        val q = if (format == CompressFormat.WEBP_LOSSLESS) 100 else quality.coerceIn(0, 100)
        val data = if (format == CompressFormat.WEBP || format == CompressFormat.WEBP_LOSSY || format == CompressFormat.WEBP_LOSSLESS) {
            val rgba = ByteArray(pixels.size * 4)
            for ((i, c) in pixels.withIndex()) {
                rgba[4 * i] = (c shr 16).toByte()
                rgba[4 * i + 1] = (c shr 8).toByte()
                rgba[4 * i + 2] = c.toByte()
                rgba[4 * i + 3] = (c ushr 24).toByte()
            }
            app.absentmotion.pc.engine.DesktopNative.encodeWebp(rgba, width, height, q, format == CompressFormat.WEBP_LOSSLESS || (format == CompressFormat.WEBP && q == 100))
        } else {
            val kind = if (format == CompressFormat.PNG) EncodedImageFormat.PNG else EncodedImageFormat.JPEG
            image.use { it.encodeToData(kind, q)?.use { d -> d.bytes } }
        } ?: return false
        out.write(data)
        return true
    }
    fun copy(config: Config, mutable: Boolean): Bitmap = Bitmap(width, height, pixels.copyOf())
    fun eraseColor(c: Int) = pixels.fill(c)

    enum class Config { ARGB_8888, RGB_565, ALPHA_8, HARDWARE, RGBA_F16 }
    enum class CompressFormat { JPEG, PNG, WEBP, WEBP_LOSSY, WEBP_LOSSLESS }

    companion object {
        internal fun argbOf(skia: org.jetbrains.skia.Bitmap): IntArray = IntArray(skia.width * skia.height).also { copyPixels(skia, it) }
        internal fun copyPixels(skia: org.jetbrains.skia.Bitmap, out: IntArray) {
            if (out.isNotEmpty() && out.size >= skia.width * skia.height) out.pixmap(skia.width, skia.height) { dst -> skia.peekPixels()?.use { it.readPixels(dst) } }
        }
        internal fun fromImage(image: org.jetbrains.skia.Image): Bitmap = Bitmap(image.width, image.height).also { out ->
            if (out.pixels.isNotEmpty()) out.pixels.pixmap(out.width, out.height) { image.readPixels(it, 0, 0, false) }
        }
        private fun draw(w: Int, h: Int, paint: (org.jetbrains.skia.Canvas) -> Unit): Bitmap {
            return Surface.makeRasterN32Premul(w.coerceAtLeast(1), h.coerceAtLeast(1)).use { surface ->
                surface.canvas.clear(0)
                paint(surface.canvas)
                surface.makeImageSnapshot().use { fromImage(it) }
            }
        }
        @JvmStatic fun createBitmap(w: Int, h: Int, config: Config = Config.ARGB_8888) = Bitmap(w.coerceAtLeast(1), h.coerceAtLeast(1))
        @JvmStatic fun createBitmap(src: Bitmap, x: Int, y: Int, w: Int, h: Int) = Bitmap(w, h).also { out -> src.getPixels(out.pixels, 0, w, x, y, w, h) }
        @JvmStatic fun createBitmap(colors: IntArray, w: Int, h: Int, config: Config) = Bitmap(w, h, colors.copyOf(w * h))
        @JvmStatic fun createBitmap(src: Bitmap, x: Int, y: Int, w: Int, h: Int, m: Matrix?, filter: Boolean): Bitmap {
            val part = createBitmap(src, x, y, w, h)
            if (m == null || m.isIdentity()) return part
            val pts = floatArrayOf(0f, 0f, w.toFloat(), 0f, 0f, h.toFloat(), w.toFloat(), h.toFloat())
            m.mapPoints(pts)
            val minX = minOf(pts[0], pts[2], pts[4], pts[6]); val minY = minOf(pts[1], pts[3], pts[5], pts[7])
            val outW = Math.round(maxOf(pts[0], pts[2], pts[4], pts[6]) - minX).coerceAtLeast(1); val outH = Math.round(maxOf(pts[1], pts[3], pts[5], pts[7]) - minY).coerceAtLeast(1)
            val v = m.v
            return part.image.use { img ->
                draw(outW, outH) { c ->
                    c.concat(org.jetbrains.skia.Matrix33(v[0], v[1], v[2] - minX, v[3], v[4], v[5] - minY, 0f, 0f, 1f))
                    c.drawImage(img, 0f, 0f)
                }
            }
        }
        @JvmStatic fun createScaledBitmap(src: Bitmap, w: Int, h: Int, filter: Boolean): Bitmap = src.image.use { img ->
            draw(w, h) { c -> c.drawImageRect(img, org.jetbrains.skia.Rect.makeWH(img.width.toFloat(), img.height.toFloat()), org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()), if (filter) org.jetbrains.skia.FilterMipmap(org.jetbrains.skia.FilterMode.LINEAR, org.jetbrains.skia.MipmapMode.NONE) else SamplingMode.DEFAULT, null, true) }
        }
    }
}

private const val MAX_PIXELS = 100_000_000L

private inline fun <T> IntArray.pixmap(width: Int, height: Int, block: (org.jetbrains.skia.Pixmap) -> T): T = usePinned { pin ->
    org.jetbrains.skia.Pixmap.make(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL), pin.addressOf(0).rawValue, width * 4).use(block)
}

object BitmapFactory {
    class Options { var inBitmap: Bitmap? = null; var inScaled = true; var inDensity = 0; var inTargetDensity = 0; var inPremultiplied = true; var inJustDecodeBounds = false; var inSampleSize = 1; var outWidth = 0; var outHeight = 0; var outMimeType: String? = null; var inPreferredConfig: Bitmap.Config? = null; var inPreferredColorSpace: ColorSpace? = null; var inMutable = false }

    private fun drawScaled(img: org.jetbrains.skia.Image, outW: Int, outH: Int): Bitmap =
        Surface.makeRasterN32Premul(outW.coerceAtLeast(1), outH.coerceAtLeast(1)).use { surface ->
            surface.canvas.clear(0)
            surface.canvas.drawImageRect(
                img,
                org.jetbrains.skia.Rect.makeWH(img.width.toFloat(), img.height.toFloat()),
                org.jetbrains.skia.Rect.makeWH(outW.coerceAtLeast(1).toFloat(), outH.coerceAtLeast(1).toFloat()),
                org.jetbrains.skia.FilterMipmap(org.jetbrains.skia.FilterMode.LINEAR, org.jetbrains.skia.MipmapMode.NONE),
                null,
                true,
            )
            surface.makeImageSnapshot().use { Bitmap.fromImage(it) }
        }

    private fun thumbnail(bytes: ByteArray, side: Int, oriented: Boolean): CGImageRef? {
        if (bytes.isEmpty()) return null
        val data = bytes.usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.toLong()) } ?: return null
        val source = CGImageSourceCreateWithData(data, null)
        CFRelease(data)
        source ?: return null
        val options = CFDictionaryCreateMutable(null, 4, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val max = memScoped { CFNumberCreate(null, kCFNumberIntType, alloc<IntVar>().apply { value = side.coerceAtLeast(1) }.ptr) }
        if (options != null && max != null) {
            CFDictionarySetValue(options, kCGImageSourceCreateThumbnailFromImageAlways, kCFBooleanTrue)
            CFDictionarySetValue(options, kCGImageSourceCreateThumbnailWithTransform, if (oriented) kCFBooleanTrue else kCFBooleanFalse)
            CFDictionarySetValue(options, kCGImageSourceShouldCache, kCFBooleanFalse)
            CFDictionarySetValue(options, kCGImageSourceThumbnailMaxPixelSize, max)
        }
        val image = if (options != null && max != null) CGImageSourceCreateThumbnailAtIndex(source, 0u, options) else null
        max?.let { CFRelease(it) }
        options?.let { CFRelease(it) }
        CFRelease(source)
        return image
    }

    private fun drawInto(image: CGImageRef, width: Int, height: Int, out: IntArray): Boolean {
        if (out.size < width * height || width <= 0 || height <= 0) return false
        val space = CGColorSpaceCreateWithName(kCGColorSpaceSRGB) ?: return false
        val drawn = out.usePinned { pin ->
            val context = CGBitmapContextCreate(pin.addressOf(0), width.toULong(), height.toULong(), 8uL, (width * 4).toULong(), space, CGImageAlphaInfo.kCGImageAlphaPremultipliedFirst.value or kCGBitmapByteOrder32Little)
            if (context == null) false else {
                CGContextSetBlendMode(context, CGBlendMode.kCGBlendModeCopy)
                CGContextSetInterpolationQuality(context, kCGInterpolationHigh)
                CGContextDrawImage(context, CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()), image)
                CGContextRelease(context)
                true
            }
        }
        CGColorSpaceRelease(space)
        if (drawn) for (i in 0 until width * height) {
            val c = out[i]
            val a = c ushr 24
            if (a == 0 || a == 255) continue
            val r = minOf(255, (((c shr 16) and 255) * 255 + a / 2) / a)
            val g = minOf(255, (((c shr 8) and 255) * 255 + a / 2) / a)
            val b = minOf(255, ((c and 255) * 255 + a / 2) / a)
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return drawn
    }

    private fun decodeScaled(bytes: ByteArray, width: Int, height: Int, out: IntArray): Boolean {
        val image = thumbnail(bytes, maxOf(width, height), false) ?: return false
        try { return drawInto(image, width, height, out) } finally { CGImageRelease(image) }
    }

    private const val MAX_ENCODED_BYTES = 128 * 1024 * 1024

    private fun readBounded(input: InputStream, limit: Int = MAX_ENCODED_BYTES): ByteArray? {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            total += n
            if (total > limit) return null
            out.write(buffer, 0, n)
        }
    }

    @JvmStatic fun decodeStream(input: InputStream?, pad: Rect? = null, options: Options? = null): Bitmap? = input?.let {
        val bytes = try { readBounded(it) } catch (_: OutOfMemoryError) { null } catch (_: Throwable) { null } ?: return null
        decodeBytes(bytes, options)
    }

    private fun decodeBytes(bytes: ByteArray, options: Options?): Bitmap? {
        return runCatching {
            org.jetbrains.skia.Data.makeFromBytes(bytes).use { data ->
                org.jetbrains.skia.Codec.makeFromData(data).use { codec ->
                    options?.apply { outWidth = codec.width; outHeight = codec.height }
                    if (options?.inJustDecodeBounds == true) return null
                    if (codec.width.toLong() * codec.height > MAX_PIXELS) return null
                    val s = options?.inSampleSize?.coerceAtLeast(1) ?: 1
                    val outW = (codec.width / s).coerceAtLeast(1)
                    val outH = (codec.height / s).coerceAtLeast(1)
                    val out = options?.inBitmap?.takeIf { !it.isRecycled && it.width == outW && it.height == outH && it.pixels.size == outW * outH } ?: Bitmap(outW, outH)
                    if (s == 1) {
                        org.jetbrains.skia.Bitmap().use { pixels ->
                            pixels.allocPixels(ImageInfo(codec.width, codec.height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
                            codec.readPixels(pixels)
                            Bitmap.copyPixels(pixels, out.pixels)
                        }
                    } else if (!decodeScaled(bytes, outW, outH, out.pixels)) {
                        org.jetbrains.skia.Image.makeFromEncoded(bytes).use { img -> drawScaled(img, outW, outH) }.pixels.copyInto(out.pixels)
                    }
                    out
                }
            }
        }.getOrNull()
    }

    @JvmStatic fun decodeStream(input: InputStream?): Bitmap? = decodeStream(input, null, null)
    @JvmStatic fun decodeFile(path: String, options: Options? = null): Bitmap? = java.io.File(path).takeIf { it.isFile }?.inputStream()?.use { decodeStream(it, null, options) }
    internal fun decodeThumb(file: java.io.File, side: Int): Bitmap? {
        if (!file.isFile) return null
        val target = side.coerceAtLeast(1)
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return runCatching {
            val pixels = org.jetbrains.skia.Data.makeFromBytes(bytes).use { data -> org.jetbrains.skia.Codec.makeFromData(data).use { it.width.toLong() * it.height } }
            if (pixels <= 0 || pixels > MAX_PIXELS) return null
            thumbnail(bytes, target, true)?.let { image ->
                try {
                    val w = CGImageGetWidth(image).toInt()
                    val h = CGImageGetHeight(image).toInt()
                    Bitmap(w.coerceAtLeast(1), h.coerceAtLeast(1)).takeIf { drawInto(image, w, h, it.pixels) }
                } finally { CGImageRelease(image) }
            } ?: org.jetbrains.skia.Image.makeFromEncoded(bytes).use { img ->
                val w = img.width
                val h = img.height
                if (w <= 0 || h <= 0) return null
                val scale = minOf(1f, target.toFloat() / maxOf(w, h))
                drawScaled(img, (w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
        }.getOrNull()
    }
    @JvmStatic fun decodeByteArray(data: ByteArray, offset: Int, length: Int, options: Options? = null): Bitmap? = decodeBytes(if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length), options)
}

class Matrix {
    val v = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
    fun reset() { setValues(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)) }
    fun setValues(a: FloatArray) { a.copyInto(v, 0, 0, 9) }
    fun getValues(out: FloatArray) { v.copyInto(out) }
    fun set(m: Matrix) = setValues(m.v)
    private fun mul(a: FloatArray, b: FloatArray) = FloatArray(9) { i -> val r = i / 3; val c = i % 3; a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c] }
    fun preConcat(m: Matrix): Boolean { setValues(mul(v, m.v)); return true }
    fun postConcat(m: Matrix): Boolean { setValues(mul(m.v, v)); return true }
    fun setConcat(a: Matrix, b: Matrix): Boolean { setValues(mul(a.v, b.v)); return true }
    fun postTranslate(x: Float, y: Float) = postConcat(Matrix().apply { v[2] = x; v[5] = y })
    fun preTranslate(x: Float, y: Float) = preConcat(Matrix().apply { v[2] = x; v[5] = y })
    fun setTranslate(x: Float, y: Float) { reset(); v[2] = x; v[5] = y }
    fun postScale(x: Float, y: Float) = postConcat(Matrix().apply { v[0] = x; v[4] = y })
    fun postScale(x: Float, y: Float, px: Float, py: Float) = postConcat(Matrix().apply { v[0] = x; v[4] = y; v[2] = px - x * px; v[5] = py - y * py })
    fun preScale(x: Float, y: Float) = preConcat(Matrix().apply { v[0] = x; v[4] = y })
    fun preSkew(x: Float, y: Float) = preConcat(Matrix().apply { v[1] = x; v[3] = y })
    fun postSkew(x: Float, y: Float) = postConcat(Matrix().apply { v[1] = x; v[3] = y })
    fun setScale(x: Float, y: Float) { reset(); v[0] = x; v[4] = y }
    private fun rot(d: Float, px: Float, py: Float) = Matrix().apply { val r = Math.toRadians(d.toDouble()); val c = Math.cos(r).toFloat(); val s = Math.sin(r).toFloat(); setValues(floatArrayOf(c, -s, px - c * px + s * py, s, c, py - s * px - c * py, 0f, 0f, 1f)) }
    fun postRotate(d: Float) = postConcat(rot(d, 0f, 0f))
    fun postRotate(d: Float, px: Float, py: Float) = postConcat(rot(d, px, py))
    fun preRotate(d: Float) = preConcat(rot(d, 0f, 0f))
    fun setRotate(d: Float) = setValues(rot(d, 0f, 0f).v)
    fun mapPoints(pts: FloatArray) = mapPoints(pts, pts)
    fun mapPoints(dst: FloatArray, src: FloatArray) {
        var i = 0
        while (i + 1 < src.size) {
            val x = src[i]; val y = src[i + 1]; val w = v[6] * x + v[7] * y + v[8]
            dst[i] = (v[0] * x + v[1] * y + v[2]) / w; dst[i + 1] = (v[3] * x + v[4] * y + v[5]) / w; i += 2
        }
    }
    fun mapVectors(pts: FloatArray) { var i = 0; while (i + 1 < pts.size) { val x = pts[i]; val y = pts[i + 1]; pts[i] = v[0] * x + v[1] * y; pts[i + 1] = v[3] * x + v[4] * y; i += 2 } }
    fun invert(out: Matrix): Boolean {
        val a = v; val det = a[0] * (a[4] * a[8] - a[5] * a[7]) - a[1] * (a[3] * a[8] - a[5] * a[6]) + a[2] * (a[3] * a[7] - a[4] * a[6])
        if (det == 0f) return false
        val d = 1f / det
        out.setValues(floatArrayOf(
            (a[4] * a[8] - a[5] * a[7]) * d, (a[2] * a[7] - a[1] * a[8]) * d, (a[1] * a[5] - a[2] * a[4]) * d,
            (a[5] * a[6] - a[3] * a[8]) * d, (a[0] * a[8] - a[2] * a[6]) * d, (a[2] * a[3] - a[0] * a[5]) * d,
            (a[3] * a[7] - a[4] * a[6]) * d, (a[1] * a[6] - a[0] * a[7]) * d, (a[0] * a[4] - a[1] * a[3]) * d))
        return true
    }
    fun isIdentity() = v.contentEquals(floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f))
    companion object { const val MSCALE_X = 0; const val MSKEW_X = 1; const val MTRANS_X = 2; const val MSKEW_Y = 3; const val MSCALE_Y = 4; const val MTRANS_Y = 5; const val MPERSP_0 = 6; const val MPERSP_1 = 7; const val MPERSP_2 = 8 }
}

data class Rect(@JvmField var left: Int = 0, @JvmField var top: Int = 0, @JvmField var right: Int = 0, @JvmField var bottom: Int = 0) {
    fun width() = right - left
    fun height() = bottom - top
}

data class RectF(@JvmField var left: Float = 0f, @JvmField var top: Float = 0f, @JvmField var right: Float = 0f, @JvmField var bottom: Float = 0f) {
    fun width() = right - left
    fun height() = bottom - top
}

object Color {
    const val BLACK = -0x1000000; const val WHITE = -1; const val TRANSPARENT = 0; const val RED = -0x10000; const val GREEN = -0xff0100; const val BLUE = -0xffff01
    @JvmStatic fun alpha(c: Int) = c ushr 24
    @JvmStatic fun red(c: Int) = (c shr 16) and 255
    @JvmStatic fun green(c: Int) = (c shr 8) and 255
    @JvmStatic fun blue(c: Int) = c and 255
    @JvmStatic fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b
    @JvmStatic fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
    @JvmStatic fun parseColor(s: String): Int {
        val h = s.removePrefix("#")
        return when (h.length) { 6 -> (0xff000000 or h.toLong(16)).toInt(); 8 -> h.toLong(16).toInt(); else -> throw IllegalArgumentException("Unknown color") }
    }
    @JvmStatic fun colorToHSV(c: Int, hsv: FloatArray) {
        val r = red(c) / 255f; val g = green(c) / 255f; val b = blue(c) / 255f
        val max = maxOf(r, g, b); val min = minOf(r, g, b); val d = max - min
        val h = when { d == 0f -> 0f; max == r -> 60f * (((g - b) / d).mod(6f)); max == g -> 60f * ((b - r) / d + 2f); else -> 60f * ((r - g) / d + 4f) }
        hsv[0] = h; hsv[1] = if (max == 0f) 0f else d / max; hsv[2] = max
    }
    @JvmStatic fun HSVToColor(hsv: FloatArray): Int = HSVToColor(255, hsv)
    @JvmStatic fun HSVToColor(a: Int, hsv: FloatArray): Int {
        val h = (hsv[0].mod(360f)) / 60f; val s = hsv[1].coerceIn(0f, 1f); val v = hsv[2].coerceIn(0f, 1f)
        val i = h.toInt() % 6; val f = h - h.toInt(); val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
        val (r, g, b) = when (i) { 0 -> Triple(v, t, p); 1 -> Triple(q, v, p); 2 -> Triple(p, v, t); 3 -> Triple(p, q, v); 4 -> Triple(t, p, v); else -> Triple(v, p, q) }
        return argb(a, Math.round(r * 255), Math.round(g * 255), Math.round(b * 255))
    }
}

class Paint

class Canvas(private val bitmap: Bitmap) {
    fun drawColor(color: Int) = bitmap.eraseColor(color)

    fun drawBitmap(source: Bitmap, left: Float, top: Float, paint: Paint?) {
        val x0 = left.toInt(); val y0 = top.toInt()
        for (y in 0 until source.height) for (x in 0 until source.width) {
            val tx = x0 + x; val ty = y0 + y
            if (tx !in 0 until bitmap.width || ty !in 0 until bitmap.height) continue
            val s = source.getPixel(x, y); val a = s ushr 24
            if (a == 255) bitmap.setPixel(tx, ty, s) else if (a > 0) {
                val d = bitmap.getPixel(tx, ty)
                val da = d ushr 24
                if (da == 0) {
                    bitmap.setPixel(tx, ty, s)
                } else {
                    val saTerm = a * 255
                    val daTerm = da * (255 - a)
                    val oaNum = saTerm + daTerm
                    val oa = (oaNum + 127) / 255
                    fun mix(sc: Int, dc: Int) = (sc * saTerm + dc * daTerm + oaNum / 2) / oaNum
                    bitmap.setPixel(tx, ty, (oa shl 24) or (mix((s shr 16) and 255, (d shr 16) and 255) shl 16) or (mix((s shr 8) and 255, (d shr 8) and 255) shl 8) or mix(s and 255, d and 255))
                }
            }
        }
    }
}

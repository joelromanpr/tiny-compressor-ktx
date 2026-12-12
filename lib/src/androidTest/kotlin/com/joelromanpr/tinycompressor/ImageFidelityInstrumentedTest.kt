/*
 * Copyright (C) 2025 joelromanpr (Joel Roman)
 *
 * Licensed under the MIT License (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://opensource.org/licenses/MIT
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.joelromanpr.tinycompressor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
public class ImageFidelityInstrumentedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    public fun mirroredExifMovesEachCornerAndNormalizesOrientation(): Unit =
        runBlocking {
            // Read each row left to right, starting at the top.
            val corners = listOf(Color.RED, Color.GREEN, Color.BLUE, Color.YELLOW)
            val expected =
                mapOf(
                    ExifInterface.ORIENTATION_FLIP_HORIZONTAL to listOf(Color.GREEN, Color.RED, Color.YELLOW, Color.BLUE),
                    ExifInterface.ORIENTATION_FLIP_VERTICAL to listOf(Color.BLUE, Color.YELLOW, Color.RED, Color.GREEN),
                    ExifInterface.ORIENTATION_TRANSPOSE to listOf(Color.RED, Color.BLUE, Color.GREEN, Color.YELLOW),
                    ExifInterface.ORIENTATION_TRANSVERSE to listOf(Color.YELLOW, Color.GREEN, Color.BLUE, Color.RED),
                )
            val jpeg = quadrants(corners, Bitmap.CompressFormat.JPEG)
            val input = File.createTempFile("mirrored-", ".jpg", context.cacheDir)
            try {
                for ((orientation, colors) in expected) {
                    input.writeBytes(jpeg)
                    ExifInterface(input).apply {
                        setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                        saveAttributes()
                    }
                    val output = ImageCompressor.compressToByteArray(context, Source.File(input), Options(keepExif = true))
                    val exif = ExifInterface(output.inputStream())
                    val tag = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED)
                    assertEquals("EXIF $orientation", ExifInterface.ORIENTATION_NORMAL, tag)

                    val swapped = orientation >= ExifInterface.ORIENTATION_TRANSPOSE
                    val pixels = sampleQuadrants(output, "image/jpeg", if (swapped) 64 else 96, if (swapped) 96 else 64)
                    colors.forEachIndexed { index, color ->
                        val pixel = pixels[index]
                        // Allow JPEG rounding while keeping the high and low channels well separated.
                        assertTrue(
                            "EXIF $orientation quadrant $index: expected %08x, got %08x".format(Locale.ROOT, color, pixel),
                            abs(Color.red(color) - Color.red(pixel)) < 64 &&
                                abs(Color.green(color) - Color.green(pixel)) < 64 &&
                                abs(Color.blue(color) - Color.blue(pixel)) < 64,
                        )
                    }
                }
            } finally {
                input.delete()
            }
        }

    @Test
    public fun webpPreservesIntermediateAlphaWithoutResizing(): Unit =
        runBlocking {
            val alpha = listOf(32, 96, 160, 224)
            val png = quadrants(alpha.map { Color.argb(it, 60, 120, 240) }, Bitmap.CompressFormat.PNG)
            // Quality 100 is still lossy on API 28. Check only the separately encoded alpha.
            for (quality in listOf(80, 100)) {
                val output =
                    ImageCompressor.compressToByteArray(
                        context,
                        Source.Bytes(png),
                        Options(format = CompressFormat.WEBP, quality = quality, keepExif = false),
                    )
                val pixels = sampleQuadrants(output, "image/webp", 96, 64)
                assertEquals("WebP quality $quality", alpha, pixels.map { Color.alpha(it) })
            }
        }

    private fun quadrants(
        colors: List<Int>,
        format: Bitmap.CompressFormat,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888)
        return try {
            for (y in 0 until bitmap.height) {
                val row = y / (bitmap.height / 2)
                for (x in 0 until bitmap.width) {
                    val column = x / (bitmap.width / 2)
                    bitmap.setPixel(x, y, colors[2 * row + column])
                }
            }
            val bytes = ByteArrayOutputStream()
            assertTrue(bitmap.compress(format, 95, bytes))
            bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun sampleQuadrants(
        bytes: ByteArray,
        mime: String,
        width: Int,
        height: Int,
    ): List<Int> {
        val options = BitmapFactory.Options()
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        return try {
            assertEquals(mime, options.outMimeType)
            assertEquals(width, bitmap.width)
            assertEquals(height, bitmap.height)
            listOf(
                bitmap.getPixel(width / 4, height / 4),
                bitmap.getPixel(3 * width / 4, height / 4),
                bitmap.getPixel(width / 4, 3 * height / 4),
                bitmap.getPixel(3 * width / 4, 3 * height / 4),
            )
        } finally {
            bitmap.recycle()
        }
    }
}

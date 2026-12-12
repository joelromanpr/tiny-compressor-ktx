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
import android.graphics.ImageDecoder
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Compresses Android images while bounding dimensions and optionally output size.
 *
 * A [Destination.File] is replaced only after the complete result has been encoded. Compression
 * reads the source before replacing the destination. When both paths refer to the same file,
 * replacement changes that file; encoding and validation failures leave it intact.
 */
public object ImageCompressor {
    /**
     * Compresses [source] to [Options.destination] and returns the resulting file.
     *
     * [Options.maxBytes] is a strict limit on the final file, including retained EXIF metadata.
     * An [IOException] is thrown if the limit cannot be met, and an existing destination is left
     * intact. The library owns the returned cache file; callers may delete it when no longer needed.
     */
    public suspend fun compress(
        context: Context,
        source: Source,
        options: Options = Options(),
    ): File =
        withContext(Dispatchers.IO) {
            internalCompressToFile(context, source, options, null).file
        }

    /**
     * Compresses an image and reports the size, dimensions, format, and quality actually written.
     *
     * Source sizes are read before replacing a destination. For URI sources, [CompressionResult.inputBytes]
     * uses the provider's reported size when available; missing size metadata does not prevent compression.
     */
    public suspend fun compressWithResult(
        context: Context,
        source: Source,
        options: Options = Options(),
    ): CompressionResult =
        withContext(Dispatchers.IO) {
            internalCompressToFile(context, source, options, null, includeSourceSize = true)
        }

    /**
     * Compresses independent images with a bounded worker pool and returns results in input order.
     *
     * [concurrency] must be positive and defaults to one to limit bitmap memory use. Each item failure
     * is returned without stopping other items; cancellation and fatal errors stop the batch. If the
     * call does not return a complete list, its generated cache files are removed. Explicit destination
     * files are retained, and a shared [Destination.File] is rejected for multiple inputs.
     *
     * Keep source files, URI access, and source byte arrays unchanged until the batch completes.
     */
    public suspend fun compressBatch(
        context: Context,
        sources: List<Source>,
        options: Options = Options(),
        concurrency: Int = 1,
    ): List<BatchItemResult> = collectBatchResults(compressBatchAsFlow(context, sources, options, concurrency), options.destination)

    /**
     * Emits one completed item at a time, in completion order, with an aggregate completed count.
     *
     * Uses at most [concurrency] workers. Item exceptions are reported as [BatchItemResult.Failure];
     * cancellation and fatal errors stop all workers. Emitted cache files belong to the collector.
     * Delete emitted cache files when no longer needed, including after cancelling collection.
     * Generated cache files that were not emitted are removed if collection stops. Explicit destination
     * files are retained, and a shared [Destination.File] is rejected for multiple inputs.
     *
     * The input list is copied when this function is called. Keep its source files, URI access, and
     * source byte arrays unchanged until collection completes. Each collection starts a new batch.
     */
    public fun compressBatchAsFlow(
        context: Context,
        sources: List<Source>,
        options: Options = Options(),
        concurrency: Int = 1,
    ): Flow<BatchProgress> =
        batchCompressionFlow(sources, options.destination, concurrency) { source ->
            compressWithResult(context, source, options)
        }

    /**
     * Applies [constraints] and [Options.maxBytes] independently to every input.
     *
     * An image that cannot meet the limits produces a [BatchItemResult.Failure] at its input
     * index. The other images continue with at most [concurrency] workers. Cancellation aborts
     * the batch and removes generated cache files as in the unconstrained overload.
     */
    public suspend fun compressBatch(
        context: Context,
        sources: List<Source>,
        options: Options = Options(),
        constraints: CompressionConstraints,
        concurrency: Int = 1,
    ): List<BatchItemResult> =
        collectBatchResults(compressBatchAsFlow(context, sources, options, constraints, concurrency), options.destination)

    /**
     * Emits results in completion order while applying [constraints] to each image independently.
     * Images that cannot meet the limits count toward progress as [BatchItemResult.Failure].
     * The collector owns each emitted cache file, including when it stops collecting early.
     */
    public fun compressBatchAsFlow(
        context: Context,
        sources: List<Source>,
        options: Options = Options(),
        constraints: CompressionConstraints,
        concurrency: Int = 1,
    ): Flow<BatchProgress> =
        batchCompressionFlow(sources, options.destination, concurrency) { source ->
            compressWithResult(context, source, options, constraints)
        }

    /**
     * Compresses [source] into memory. [Options.destination] is ignored and is never modified.
     *
     * When JPEG EXIF retention is requested, a private temporary file is needed to save metadata;
     * it is removed before this function returns. [Options.maxBytes] is a strict limit on the final
     * byte array, including metadata, and an [IOException] is thrown if it cannot be met.
     */
    public suspend fun compressToByteArray(
        context: Context,
        source: Source,
        options: Options = Options(),
    ): ByteArray = compressBytes(context, source, options, null)

    private suspend fun compressBytes(
        context: Context,
        source: Source,
        options: Options,
        constraints: CompressionConstraints?,
    ): ByteArray =
        withContext(Dispatchers.IO) {
            validateOptions(options)
            val decoded = decodeBitmap(context, source, options)
            try {
                val format = options.format.resolveFor(decoded.mime)
                val stagingFile =
                    if (options.keepExif && format == CompressFormat.JPEG) {
                        File.createTempFile("tinycompressor-", ".jpg", context.cacheDir)
                    } else {
                        null
                    }
                try {
                    val encoded = encodeBitmap(context, source, decoded.bitmap, options, format, stagingFile, null, constraints)
                    currentCoroutineContext().ensureActive()
                    encoded.bytes ?: requireNotNull(stagingFile).readBytes()
                } finally {
                    stagingFile?.delete()
                }
            } finally {
                decoded.bitmap.recycle()
            }
        }

    /** Emits approximate progress from loading through writing, then the completed file. */
    public fun compressAsFlow(
        context: Context,
        source: Source,
        options: Options = Options(),
    ): Flow<Progress> = compressionFlow(context, source, options, null)

    private fun compressionFlow(
        context: Context,
        source: Source,
        options: Options,
        constraints: CompressionConstraints?,
    ): Flow<Progress> =
        channelFlow {
            send(Progress(Step.Loading, 0))
            val progress =
                object : ProgressEmitter {
                    override suspend fun emit(
                        step: Step,
                        percent: Int,
                    ) {
                        send(Progress(step, percent.coerceIn(0, 100)))
                    }
                }
            val resultFile =
                withContext(Dispatchers.IO) {
                    internalCompressToFile(context, source, options, progress, constraints = constraints).file
                }
            send(Progress(Step.Done, 100, resultFile))
        }

    /** Compresses without reducing quality or dimensions below [constraints]. */
    public suspend fun compress(
        context: Context,
        source: Source,
        options: Options = Options(),
        constraints: CompressionConstraints,
    ): File =
        withContext(Dispatchers.IO) {
            internalCompressToFile(context, source, options, null, constraints = constraints).file
        }

    /** Reports the actual output while enforcing [constraints]. */
    public suspend fun compressWithResult(
        context: Context,
        source: Source,
        options: Options = Options(),
        constraints: CompressionConstraints,
    ): CompressionResult =
        withContext(Dispatchers.IO) {
            internalCompressToFile(context, source, options, null, includeSourceSize = true, constraints = constraints)
        }

    /** Encodes bytes without reducing quality or dimensions below [constraints]. */
    public suspend fun compressToByteArray(
        context: Context,
        source: Source,
        options: Options = Options(),
        constraints: CompressionConstraints,
    ): ByteArray = compressBytes(context, source, options, constraints)

    /** Emits approximate stage progress while enforcing [constraints]. */
    public fun compressAsFlow(
        context: Context,
        source: Source,
        options: Options = Options(),
        constraints: CompressionConstraints,
    ): Flow<Progress> = compressionFlow(context, source, options, constraints)

    private suspend fun internalCompressToFile(
        context: Context,
        source: Source,
        options: Options,
        progress: ProgressEmitter?,
        includeSourceSize: Boolean = false,
        constraints: CompressionConstraints? = null,
    ): CompressionResult {
        validateOptions(options)
        val inputBytes = if (includeSourceSize) sourceByteCount(context, source) else null
        progress?.emit(Step.Decoding, 5)
        val decoded = decodeBitmap(context, source, options)
        try {
            progress?.emit(Step.Decoding, 40)
            val format = options.format.resolveFor(decoded.mime)
            val destination = resolveDestination(context, options.destination, format)
            val parent = requireNotNull(destination.parentFile)
            val stagingFile = File.createTempFile(".tinycompressor-", ".tmp", parent)
            try {
                progress?.emit(Step.Resizing, 55)
                val encoded = encodeBitmap(context, source, decoded.bitmap, options, format, stagingFile, progress, constraints)
                progress?.emit(Step.Writing, 95)
                currentCoroutineContext().ensureActive()
                val outputBytes = stagingFile.length()
                Files.move(
                    stagingFile.toPath(),
                    destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
                return CompressionResult(
                    file = destination,
                    inputBytes = inputBytes,
                    outputBytes = outputBytes,
                    width = encoded.width,
                    height = encoded.height,
                    format = format,
                    appliedQuality = encoded.quality,
                )
            } finally {
                stagingFile.delete()
            }
        } finally {
            decoded.bitmap.recycle()
        }
    }

    private data class DecodedImage(
        val bitmap: Bitmap,
        val mime: String,
    )

    private data class EncodedImage(
        val bytes: ByteArray?,
        val width: Int,
        val height: Int,
        val quality: Int?,
    )

    private fun sourceByteCount(
        context: Context,
        source: Source,
    ): Long? =
        when (source) {
            is Source.File -> source.file.takeIf { it.isFile }?.length()
            is Source.Bytes -> source.bytes.size.toLong()
            is Source.Uri ->
                try {
                    context.contentResolver.query(source.uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) {
                            cursor.getLong(index).takeIf { it >= 0 }
                        } else {
                            null
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    // Size metadata is optional; providers may reject queries but still allow image reads.
                    null
                }
        }

    private fun validateOptions(options: Options) {
        require(options.maxWidth > 0) { "maxWidth must be greater than zero" }
        require(options.maxHeight > 0) { "maxHeight must be greater than zero" }
        require(options.maxBytes == null || options.maxBytes > 0) { "maxBytes must be greater than zero" }
    }

    private fun decodeBitmap(
        context: Context,
        source: Source,
        options: Options,
    ): DecodedImage {
        val decoderSource =
            when (source) {
                is Source.File -> ImageDecoder.createSource(source.file)
                is Source.Uri -> ImageDecoder.createSource(context.contentResolver, source.uri)
                is Source.Bytes -> ImageDecoder.createSource(ByteBuffer.wrap(source.bytes))
            }
        var mime = "application/octet-stream"
        val bitmap =
            ImageDecoder.decodeBitmap(decoderSource) { decoder, info, _ ->
                mime = info.mimeType
                val target = computeTargetSize(info.size.width, info.size.height, options.maxWidth, options.maxHeight)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(target.width, target.height)
                decoder.setTargetColorSpace(options.colorSpace.toAndroid())
            }
        // Enforce both limits after orientation is applied. Some decoders report encoded dimensions
        // in the header, while the returned bitmap has width and height exchanged by EXIF rotation.
        val bounded = computeTargetSize(bitmap.width, bitmap.height, options.maxWidth, options.maxHeight)
        if (bitmap.width == bounded.width && bitmap.height == bounded.height) {
            return DecodedImage(bitmap, mime)
        }
        return try {
            val resized = Bitmap.createScaledBitmap(bitmap, bounded.width, bounded.height, true)
            bitmap.recycle()
            DecodedImage(resized, mime)
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    private fun resolveDestination(
        context: Context,
        destination: Destination,
        format: CompressFormat,
    ): File =
        when (destination) {
            is Destination.File -> {
                val file = destination.file.absoluteFile
                val extensionFormat =
                    when (file.extension.lowercase()) {
                        "jpg", "jpeg" -> CompressFormat.JPEG
                        "png" -> CompressFormat.PNG
                        "webp" -> CompressFormat.WEBP
                        else -> null
                    }
                require(extensionFormat == null || extensionFormat == format) {
                    "Destination extension does not match encoded $format image: $file"
                }
                ensureDirectory(requireNotNull(file.parentFile))
                require(!file.isDirectory) { "Destination must be a file: $file" }
                file
            }

            is Destination.Cache -> {
                val root = File(context.cacheDir, "tinycompressor").canonicalFile
                ensureDirectory(root)
                val directory = File(root, destination.subdir).canonicalFile
                require(directory.toPath().startsWith(root.toPath())) {
                    "Cache subdir must stay inside the tinycompressor cache directory"
                }
                ensureDirectory(directory)
                File(directory, "IMG_${UUID.randomUUID()}${format.defaultExtension()}")
            }
        }

    private fun ensureDirectory(directory: File) {
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Cannot create directory: $directory")
        }
    }

    internal fun computeTargetSize(
        srcWidth: Int,
        srcHeight: Int,
        maxWidth: Int,
        maxHeight: Int,
    ): Size {
        if (srcWidth <= 0 || srcHeight <= 0) return Size(maxWidth, maxHeight)
        val ratio =
            min(
                maxWidth.toDouble() / srcWidth,
                maxHeight.toDouble() / srcHeight,
            ).coerceAtMost(1.0)
        val outW = max(1, (srcWidth * ratio).roundToInt())
        val outH = max(1, (srcHeight * ratio).roundToInt())
        return Size(outW, outH)
    }

    internal data class Size(
        val width: Int,
        val height: Int,
    )

    // Retained for clients of the module's internal tests and for assessing sample-size behavior.
    internal fun computeSampleSize(
        srcW: Int,
        srcH: Int,
        targetW: Int,
        targetH: Int,
    ): Int {
        if (srcW <= 0 || srcH <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        var w = srcW
        var h = srcH
        while (w / 2 >= targetW && h / 2 >= targetH) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample.coerceAtLeast(1)
    }

    /** Chooses a proportional scale that makes progress on both rounded edges. */
    internal fun computeNextScale(
        baseWidth: Int,
        baseHeight: Int,
        currentWidth: Int,
        currentHeight: Int,
        proposedScale: Double,
    ): Double? {
        if (currentWidth <= 1 || currentHeight <= 1) return null
        return min(
            proposedScale,
            min(
                (currentWidth - 1).toDouble() / baseWidth,
                (currentHeight - 1).toDouble() / baseHeight,
            ),
        )
    }

    private suspend fun encodeBitmap(
        context: Context,
        source: Source,
        bitmap: Bitmap,
        options: Options,
        format: CompressFormat,
        stagingFile: File?,
        progress: ProgressEmitter?,
        constraints: CompressionConstraints? = null,
    ): EncodedImage {
        if (constraints != null) {
            require(!format.isLossy() || constraints.minQuality <= options.quality.coerceIn(0, 100)) {
                "minQuality must not exceed the requested quality"
            }
            if (bitmap.width < constraints.minWidth || bitmap.height < constraints.minHeight) {
                throw IOException("Image is smaller than the minimum ${constraints.minWidth}x${constraints.minHeight} dimensions")
            }
        }
        currentCoroutineContext().ensureActive()

        if (options.maxBytes == null) {
            progress?.emit(Step.Encoding, 70)
            val androidFormat = format.toAndroid(options.quality.coerceIn(0, 100))
            if (stagingFile != null) {
                BufferedOutputStream(FileOutputStream(stagingFile)).use { output ->
                    if (!bitmap.compress(androidFormat, options.quality.coerceIn(0, 100), output)) {
                        throw IOException("Bitmap encoder failed")
                    }
                }
                if (options.keepExif && format == CompressFormat.JPEG) {
                    readExif(context, source)?.let { writeExif(it, stagingFile) }
                }
                currentCoroutineContext().ensureActive()
                return EncodedImage(null, bitmap.width, bitmap.height, options.quality.takeIf { format.isLossy() }?.coerceIn(0, 100))
            }
            val output = ByteArrayOutputStream()
            if (!bitmap.compress(androidFormat, options.quality.coerceIn(0, 100), output)) {
                throw IOException("Bitmap encoder failed")
            }
            currentCoroutineContext().ensureActive()
            return EncodedImage(
                output.toByteArray(),
                bitmap.width,
                bitmap.height,
                options.quality.takeIf { format.isLossy() }?.coerceIn(0, 100),
            )
        }

        val maxBytes = options.maxBytes
        val probe = SizeProbe(context, source, options.keepExif, format, stagingFile, maxBytes)
        if (constraints != null) {
            return encodeWithConstraints(bitmap, options, format, probe, progress, constraints)
        }
        var quality = options.quality.coerceIn(0, 100)
        var current = bitmap
        var scale = 1.0
        try {
            repeat(128) { iteration ->
                currentCoroutineContext().ensureActive()
                progress?.emit(Step.Encoding, 70 + min(iteration, 20))
                val outputSize = probe.measure(current, quality)
                if (outputSize <= maxBytes) return probe.finish(current, quality)

                if (format.isLossy() && quality > 30) {
                    quality = max(30, (quality * 0.8).roundToInt())
                } else {
                    val ratio = sqrt(maxBytes.toDouble() / outputSize).coerceIn(0.5, 0.85)
                    // Rounding can leave a thin edge unchanged (for example 1000x2 -> 850x2).
                    // Advance far enough to shrink both edges while scaling from the original.
                    scale =
                        computeNextScale(bitmap.width, bitmap.height, current.width, current.height, scale * ratio)
                            ?: throw IOException(
                                "Cannot compress image to $maxBytes bytes while preserving aspect ratio",
                            )
                    val nextWidth = max(1, (bitmap.width * scale).roundToInt())
                    val nextHeight = max(1, (bitmap.height * scale).roundToInt())
                    val next = Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                    if (current !== bitmap) current.recycle()
                    current = next
                }
            }
            throw IOException("Cannot compress image to $maxBytes bytes within 128 attempts")
        } finally {
            if (current !== bitmap) current.recycle()
        }
    }

    /**
     * Reuse one buffer per image. Count all encoder output for the next scale estimate, but
     * stop buffering as soon as a candidate exceeds the budget. Only JPEG metadata requires
     * staging a candidate before the quality search has selected its final result.
     */
    private class SizeProbe(
        context: Context,
        source: Source,
        retainMetadata: Boolean,
        private val format: CompressFormat,
        private val stagingFile: File?,
        private val limit: Long,
    ) : OutputStream() {
        private val buffer = ByteArrayOutputStream()
        private var count = 0L
        private val keepExif = retainMetadata && format == CompressFormat.JPEG
        private val exif by lazy(LazyThreadSafetyMode.NONE) { readExif(context, source) }

        override fun write(value: Int) {
            count++
            if (count <= limit) buffer.write(value)
        }

        override fun write(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ) {
            count += length
            if (count <= limit) buffer.write(bytes, offset, length)
        }

        suspend fun measure(
            bitmap: Bitmap,
            quality: Int,
        ): Long {
            currentCoroutineContext().ensureActive()
            count = 0
            buffer.reset()
            if (!bitmap.compress(format.toAndroid(quality), quality, this)) throw IOException("Bitmap encoder failed")
            currentCoroutineContext().ensureActive()
            if (count > limit || !keepExif) return count
            val file = requireNotNull(stagingFile)
            FileOutputStream(file).use { buffer.writeTo(it) }
            exif?.let { writeExif(it, file) }
            return file.length()
        }

        fun finish(
            bitmap: Bitmap,
            quality: Int,
        ): EncodedImage {
            if (stagingFile != null && !keepExif) {
                FileOutputStream(stagingFile).use { buffer.writeTo(it) }
            }
            if (stagingFile != null && stagingFile.length() > limit) throw IOException("Encoded image exceeds $limit bytes")
            val bytes = if (stagingFile == null) buffer.toByteArray() else null
            return EncodedImage(bytes, bitmap.width, bitmap.height, quality.takeIf { format.isLossy() })
        }
    }

    private suspend fun encodeWithConstraints(
        bitmap: Bitmap,
        options: Options,
        format: CompressFormat,
        probe: SizeProbe,
        progress: ProgressEmitter?,
        constraints: CompressionConstraints,
    ): EncodedImage {
        val limit = requireNotNull(options.maxBytes)
        val ceiling = options.quality.coerceIn(0, 100)
        val minimumScale = max(constraints.minWidth.toDouble() / bitmap.width, constraints.minHeight.toDouble() / bitmap.height)
        var current = bitmap
        var scale = 1.0

        try {
            repeat(32) { iteration ->
                progress?.emit(Step.Encoding, 70 + min(iteration, 20))
                var smallestBytes = probe.measure(current, ceiling)
                if (smallestBytes <= limit) return probe.finish(current, ceiling)
                if (format.isLossy() && constraints.minQuality < ceiling) {
                    var low = constraints.minQuality
                    var high = ceiling - 1
                    var bestQuality: Int? = null
                    var lastQuality = ceiling
                    while (low <= high) {
                        val quality = low + (high - low) / 2
                        val size = probe.measure(current, quality)
                        lastQuality = quality
                        smallestBytes = min(smallestBytes, size)
                        if (size <= limit) {
                            bestQuality = quality
                            low = quality + 1
                        } else {
                            high = quality - 1
                        }
                    }
                    // A later unsuccessful probe may have overwritten the selected candidate.
                    if (bestQuality != null && (lastQuality == bestQuality || probe.measure(current, bestQuality) <= limit)) {
                        return probe.finish(current, bestQuality)
                    }
                }
                val nextScale = max(minimumScale, scale * sqrt(limit.toDouble() / smallestBytes).coerceIn(0.5, 0.9))
                val nextWidth = max(constraints.minWidth, (bitmap.width * nextScale).roundToInt())
                val nextHeight = max(constraints.minHeight, (bitmap.height * nextScale).roundToInt())
                if (nextWidth >= current.width && nextHeight >= current.height) {
                    throw IOException("Cannot fit $limit bytes at the minimum quality and dimensions")
                }
                val next = Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                if (current !== bitmap) current.recycle()
                current = next
                scale = nextScale
            }
            throw IOException("Cannot fit $limit bytes within 32 dimension adjustments")
        } finally {
            if (current !== bitmap) current.recycle()
        }
    }

    private fun readExif(
        context: Context,
        source: Source,
    ): Map<String, String>? {
        val sourceExif =
            try {
                when (source) {
                    is Source.File -> ExifInterface(source.file.absolutePath)
                    is Source.Uri ->
                        context.contentResolver.openInputStream(source.uri).use { input ->
                            if (input == null) return null
                            ExifInterface(input)
                        }
                    is Source.Bytes -> ExifInterface(ByteArrayInputStream(source.bytes))
                }
            } catch (_: IOException) {
                // Formats without readable EXIF should still be compressible.
                return null
            }
        val tags =
            arrayOf(
                ExifInterface.TAG_MAKE,
                ExifInterface.TAG_MODEL,
                ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_DATETIME_ORIGINAL,
                ExifInterface.TAG_WHITE_BALANCE,
                ExifInterface.TAG_F_NUMBER,
                ExifInterface.TAG_EXPOSURE_TIME,
                ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                ExifInterface.TAG_FOCAL_LENGTH,
                ExifInterface.TAG_GPS_LATITUDE,
                ExifInterface.TAG_GPS_LATITUDE_REF,
                ExifInterface.TAG_GPS_LONGITUDE,
                ExifInterface.TAG_GPS_LONGITUDE_REF,
            )
        return buildMap {
            for (tag in tags) {
                sourceExif.getAttribute(tag)?.let { put(tag, it) }
            }
        }
    }

    private fun writeExif(
        attributes: Map<String, String>,
        output: File,
    ) {
        val outputExif = ExifInterface(output.absolutePath)
        for ((tag, value) in attributes) outputExif.setAttribute(tag, value)
        // ImageDecoder applies the source orientation to pixels; retaining its EXIF orientation
        // would cause viewers to rotate the already-oriented output again.
        outputExif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        outputExif.saveAttributes()
    }

    internal fun guessMimeFromName(name: String): String? {
        val lower = name.lowercase()
        return when {
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".webp") -> "image/webp"
            else -> null
        }
    }
}

private interface ProgressEmitter {
    suspend fun emit(
        step: Step,
        percent: Int,
    )
}

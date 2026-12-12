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

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/** Test-only provider whose images stay readable even when size metadata is unavailable. */
public class ResultImageProvider : ContentProvider() {
    private val jpegOpens = AtomicInteger()
    private val jpegBytes: ByteArray by lazy {
        val file = File.createTempFile("result-exif-", ".jpg", requireNotNull(context).cacheDir)
        try {
            file.writeBytes(noisyImage())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_MAKE, "Test Camera")
                saveAttributes()
            }
            file.readBytes()
        } finally {
            file.delete()
        }
    }

    private val imageBytes: ByteArray by lazy {
        val bitmap = Bitmap.createBitmap(80, 40, Bitmap.Config.ARGB_8888)
        try {
            ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = if (uri.lastPathSegment == "exif") "image/jpeg" else "image/png"

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        if (uri.lastPathSegment == "rejected") throw UnsupportedOperationException("Size queries are unavailable")
        if (uri.lastPathSegment == "exif" && projection?.singleOrNull() == "opens") {
            return MatrixCursor(arrayOf("opens")).apply { addRow(arrayOf(jpegOpens.get())) }
        }
        return MatrixCursor(arrayOf(OpenableColumns.SIZE)).apply {
            addRow(arrayOf(if (uri.lastPathSegment == "known") imageBytes.size.toLong() else null))
        }
    }

    override fun openFile(
        uri: Uri,
        mode: String,
    ): ParcelFileDescriptor {
        val jpeg = uri.lastPathSegment == "exif"
        val file = File.createTempFile("result-source-", if (jpeg) ".jpg" else ".png", requireNotNull(context).cacheDir)
        try {
            file.writeBytes(if (jpeg) jpegBytes else imageBytes)
            if (jpeg) jpegOpens.incrementAndGet()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally {
            // The open descriptor remains readable after its directory entry is removed.
            file.delete()
        }
    }

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = throw UnsupportedOperationException()

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = throw UnsupportedOperationException()
}

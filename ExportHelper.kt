package com.colouring.pagemaker.storage

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileOutputStream

object ExportHelper {

    fun saveA4PngToGallery(
        context: Context,
        bitmap: Bitmap,
        folderName: String,
        baseFileName: String
    ): Uri? {
        val cleanFolder = folderName.replace(Regex("[^a-zA-Z0-9 _-]"), "_").trim().ifEmpty { "General" }
        val cleanName = baseFileName.substringBeforeLast('.')
            .replace(Regex("[^a-zA-Z0-9 _-]"), "_")
            .trim()
            .ifEmpty { "page_${System.currentTimeMillis()}" } + "_A4.png"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, cleanName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/ColouringPages/$cleanFolder"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            uri
        } else {
            val picturesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            val targetDir = File(picturesDir, "ColouringPages/$cleanFolder")
            if (!targetDir.exists()) targetDir.mkdirs()
            val file = File(targetDir, cleanName)
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            Uri.fromFile(file)
        }
    }

    fun exportA4PdfBook(
        context: Context,
        a4ImageUris: List<Uri>,
        folderName: String
    ): Uri? {
        if (a4ImageUris.isEmpty()) return null
        val pdfDocument = PdfDocument()

        try {
            a4ImageUris.forEachIndexed { index, uri ->
                val bitmap = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it)
                } ?: return@forEachIndexed

                val isLandscape = bitmap.width > bitmap.height
                // Standard A4 dimensions in PostScript points (72 DPI): 595 x 842 pts
                val pageWidth = if (isLandscape) 842 else 595
                val pageHeight = if (isLandscape) 595 else 842

                val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, index + 1).create()
                val page = pdfDocument.startPage(pageInfo)
                page.canvas.drawBitmap(bitmap, null, Rect(0, 0, pageWidth, pageHeight), null)
                pdfDocument.finishPage(page)
                bitmap.recycle()
            }

            val cleanFolder = folderName.replace(Regex("[^a-zA-Z0-9 _-]"), "_").trim().ifEmpty { "ColouringBook" }
            val pdfName = "${cleanFolder}_A4_ColouringBook.pdf"

            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Files.FileColumns.DISPLAY_NAME, pdfName)
                    put(MediaStore.Files.FileColumns.MIME_TYPE, "application/pdf")
                    put(
                        MediaStore.Files.FileColumns.RELATIVE_PATH,
                        "${Environment.DIRECTORY_DOCUMENTS}/ColouringPages"
                    )
                    put(MediaStore.Files.FileColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val collection = MediaStore.Files.getContentUri("external")
                val pdfUri = resolver.insert(collection, values) ?: return null
                resolver.openOutputStream(pdfUri)?.use { out ->
                    pdfDocument.writeTo(out)
                }
                values.clear()
                values.put(MediaStore.Files.FileColumns.IS_PENDING, 0)
                resolver.update(pdfUri, values, null, null)
                pdfUri
            } else {
                val docsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS)
                val targetDir = File(docsDir, "ColouringPages")
                if (!targetDir.exists()) targetDir.mkdirs()
                val file = File(targetDir, pdfName)
                FileOutputStream(file).use { out ->
                    pdfDocument.writeTo(out)
                }
                Uri.fromFile(file)
            }
        } finally {
            pdfDocument.close()
        }
    }
}

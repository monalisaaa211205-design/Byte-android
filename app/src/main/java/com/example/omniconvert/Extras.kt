package com.example.omniconvert

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object Extras {

    suspend fun rotateImages(context: Context, uris: List<Uri>, angle: Int): List<Result<Uri>> =
        withContext(Dispatchers.IO) {
            val stamp = System.currentTimeMillis()
            uris.mapIndexed { i, uri ->
                runCatching { rotateOne(context, uri, angle, "rotated_${stamp}_${i + 1}") }
            }
        }

    private fun rotateOne(context: Context, uri: Uri, angle: Int, name: String): Uri {
        val resolver = context.contentResolver
        val png = resolver.getType(uri) == "image/png"   // keeps transparency

        val original = ImageConverter.decodeAndCorrectOrientation(context, uri)
            ?: throw Exception("Could not read the picture.")
        val matrix = Matrix().apply { postRotate(angle.toFloat()) }
        val turned = Bitmap.createBitmap(
            original, 0, 0, original.width, original.height, matrix, true
        )
        if (turned !== original) original.recycle()

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name + if (png) ".png" else ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, if (png) "image/png" else "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/OmniConvert")
        }
        val out = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw Exception("Could not create the picture.")
        try {
            val format = if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            resolver.openOutputStream(out)?.use {
                if (!turned.compress(format, 95, it)) throw Exception("Could not save the picture.")
            } ?: throw Exception("Could not save the picture.")
        } catch (e: Exception) {
            resolver.delete(out, null, null)
            throw e
        } finally {
            turned.recycle()
        }
        return out
    }

    suspend fun rotatePdf(context: Context, uri: Uri, angle: Int): Result<Uri> =
        editPdf(context, uri, "", "rotated") { doc ->
            if (doc.isEncrypted) throw Exception("This PDF is locked. Unlock it first.")
            for (page in doc.pages) page.rotation = (page.rotation + angle) % 360
        }

    suspend fun lockPdf(context: Context, uri: Uri, password: String): Result<Uri> =
        editPdf(context, uri, "", "locked") { doc ->
            if (doc.isEncrypted) throw Exception("This PDF is already locked.")
            val policy = StandardProtectionPolicy(password, password, AccessPermission())
            policy.encryptionKeyLength = 256
            doc.protect(policy)
        }

    suspend fun unlockPdf(context: Context, uri: Uri, password: String): Result<Uri> =
        editPdf(context, uri, password, "unlocked") { doc ->
            if (!doc.isEncrypted) throw Exception("This PDF is not locked.")
            doc.setAllSecurityToBeRemoved(true)
        }
    suspend fun changePassword(
        context: Context, uri: Uri, oldPassword: String, newPassword: String
    ): Result<Uri> =
        editPdf(context, uri, oldPassword, "locked") { doc ->
            if (!doc.isEncrypted) throw Exception("This PDF is not locked.")
            val policy = StandardProtectionPolicy(newPassword, newPassword, AccessPermission())
            policy.encryptionKeyLength = 256
            doc.protect(policy)
        }

    private suspend fun editPdf(
        context: Context,
        uri: Uri,
        password: String,
        prefix: String,
        change: (PDDocument) -> Unit
    ): Result<Uri> = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context.applicationContext)
        runCatching {
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw Exception("Could not open the PDF.")
                input.use { stream ->
                    PDDocument.load(stream, password).use { doc ->
                        change(doc)
                        PdfTools.savePdf(context, "${prefix}_${System.currentTimeMillis()}.pdf", "") {
                            doc.save(it)
                        }
                    }
                }
            } catch (e: InvalidPasswordException) {
                throw Exception("Wrong password, or the PDF is locked.")
            }
        }
    }
}

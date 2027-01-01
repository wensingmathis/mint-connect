package com.mintconnect.app

import android.annotation.TargetApi
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.mintconnect.app.protocol.Protocol
import com.mintconnect.app.protocol.ProtocolException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

data class OutgoingFile(
    val uri: Uri,
    val name: String,
    val size: Long,
    val sha256: String,
)

/** SAF helpers and non-overwriting receive sinks. */
object FileTransfers {
    fun inspect(context: Context, uri: Uri): OutgoingFile {
        var displayName: String? = null
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null, null, null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && !cursor.isNull(nameIndex)) displayName = cursor.getString(nameIndex)
            }
        }
        val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotEmpty() } ?: "fichier"
        val name = Protocol.safeFilename(displayName ?: fallback)
        val digest = MessageDigest.getInstance("SHA-256")
        var size = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buffer = ByteArray(65536)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) continue
                digest.update(buffer, 0, count)
                size += count
                if (size > Protocol.MAX_PAYLOAD_BYTES) throw ProtocolException("fichier trop volumineux")
            }
        } ?: throw ProtocolException("impossible d'ouvrir le fichier")
        return OutgoingFile(uri, name, size, com.mintconnect.app.protocol.Crypto.hex(digest.digest()))
    }

    fun open(context: Context, file: OutgoingFile): InputStream =
        context.contentResolver.openInputStream(file.uri)
            ?: throw ProtocolException("impossible de rouvrir le fichier")

    fun createReceiveSink(context: Context, filename: String): ReceiveSink {
        val safeName = Protocol.safeFilename(filename)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            createMediaStoreSink(context, safeName)
        } else {
            createFileSink(context, safeName)
        }
    }

    @TargetApi(Build.VERSION_CODES.Q)
    private fun createMediaStoreSink(context: Context, filename: String): ReceiveSink {
        val resolver = context.contentResolver
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = "${Environment.DIRECTORY_DOWNLOADS}/MintConnect/"
        var candidate = filename
        var number = 0
        while (number < 10000) {
            val projection = arrayOf(MediaStore.MediaColumns._ID)
            val selection = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
                "${MediaStore.MediaColumns.RELATIVE_PATH}=?"
            val exists = resolver.query(
                collection, projection, selection, arrayOf(candidate, relativePath), null,
            )?.use { it.moveToFirst() } == true
            if (!exists) break
            number++
            candidate = numberedName(filename, number)
        }
        if (number >= 10000) throw ProtocolException("trop de fichiers du même nom")
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, candidate)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/octet-stream")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw ProtocolException("MediaStore a refusé le fichier")
        val output = resolver.openOutputStream(uri, "w") ?: throw ProtocolException("flux de réception indisponible")
        return ReceiveSink(context, candidate, uri, null, output)
    }

    private fun createFileSink(context: Context, filename: String): ReceiveSink {
        val root = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val directory = File(root, "MintConnect")
        if (!directory.exists() && !directory.mkdirs()) throw ProtocolException("dossier de réception indisponible")
        var number = 0
        while (number < 10000) {
            val candidate = if (number == 0) filename else numberedName(filename, number)
            val file = File(directory, candidate)
            if (file.createNewFile()) {
                return ReceiveSink(context, candidate, null, file, FileOutputStream(file))
            }
            number++
        }
        throw ProtocolException("trop de fichiers du même nom")
    }

    private fun numberedName(filename: String, number: Int): String {
        val dot = filename.lastIndexOf('.')
        return if (dot > 0) {
            filename.substring(0, dot) + " ($number)" + filename.substring(dot)
        } else {
            "$filename ($number)"
        }
    }
}

class ReceiveSink internal constructor(
    private val context: Context,
    val displayName: String,
    private val mediaUri: Uri?,
    private val file: File?,
    val output: OutputStream,
) {
    val location: String get() = mediaUri?.toString() ?: file?.path ?: displayName

    fun commit() {
        output.close()
        if (mediaUri != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(mediaUri, values, null, null)
        }
    }

    fun abort() {
        runCatching { output.close() }
        val uri = mediaUri
        if (uri != null) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        } else {
            runCatching { file?.delete() }
        }
    }
}

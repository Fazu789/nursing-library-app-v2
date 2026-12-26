package com.example.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.IOException
import java.util.Locale

data class SelectedPdfAttachment(
  val uriString: String,
  val fileName: String,
  val sizeBytes: Long,
  val formattedSize: String,
  val mimeType: String,
  val isPdfSignatureVerified: Boolean
)

sealed interface PdfValidationResult {
  data class Valid(val attachment: SelectedPdfAttachment) : PdfValidationResult
  data class Invalid(val errorMessage: String) : PdfValidationResult
}

object PdfAttachmentValidator {
  const val MAX_PDF_SIZE_BYTES: Long = 25L * 1024L * 1024L // 25 MB
  private const val PDF_MAGIC_PREFIX = "%PDF-"
  private const val READ_BUFFER_BYTES = 8192

  fun formatFileSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) {
      return String.format(Locale.US, "%.1f KB", kb.coerceAtLeast(0.1))
    }
    val mb = kb / 1024.0
    return String.format(Locale.US, "%.2f MB", mb)
  }

  /**
   * Validates that [uri] points to an accessible, non-empty, <= [maxBytes] document
   * whose MIME type (when reported) and actual file header bytes match the PDF specification (%PDF-).
   */
  fun validatePdfUri(
    context: Context,
    uri: Uri,
    maxBytes: Long = MAX_PDF_SIZE_BYTES
  ): PdfValidationResult {
    val resolver = context.contentResolver

    val reportedMime = try {
      resolver.getType(uri)?.trim()?.lowercase(Locale.US)
    } catch (_: Exception) {
      null
    }

    if (!reportedMime.isNullOrBlank() &&
      reportedMime != "application/pdf" &&
      reportedMime != "application/x-pdf" &&
      reportedMime != "application/octet-stream"
    ) {
      return PdfValidationResult.Invalid(
        "Unsupported file type ($reportedMime). Please choose a valid PDF document."
      )
    }

    var resolvedName: String? = null
    var reportedSize: Long? = null

    try {
      resolver.query(
        uri,
        arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
        null,
        null,
        null
      )?.use { cursor ->
        if (cursor.moveToFirst()) {
          val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
          if (nameIdx != -1 && !cursor.isNull(nameIdx)) {
            resolvedName = cursor.getString(nameIdx)
          }
          val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
          if (sizeIdx != -1 && !cursor.isNull(sizeIdx)) {
            reportedSize = cursor.getLong(sizeIdx)
          }
        }
      }
    } catch (_: SecurityException) {
      return PdfValidationResult.Invalid(
        "Permission denied accessing the selected file. Please pick the PDF again."
      )
    } catch (_: Exception) {
      // Some providers omit OpenableColumns metadata; stream validation below remains authoritative.
    }

    if (reportedSize != null && reportedSize!! == 0L) {
      return PdfValidationResult.Invalid("The selected PDF file is empty (0 B).")
    }
    if (reportedSize != null && reportedSize!! > maxBytes) {
      return PdfValidationResult.Invalid(
        "PDF file is too large (${formatFileSize(reportedSize!!)}). Maximum allowed size is ${formatFileSize(maxBytes)}."
      )
    }

    val safeName = resolvedName?.takeIf { it.isNotBlank() }
      ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
      ?: "selected_document.pdf"

    return try {
      resolver.openInputStream(uri)?.use { stream ->
        val headerBuf = ByteArray(64)
        var headerCount = 0
        while (headerCount < headerBuf.size) {
          val read = stream.read(headerBuf, headerCount, headerBuf.size - headerCount)
          if (read <= 0) break
          headerCount += read
        }

        if (headerCount == 0) {
          return PdfValidationResult.Invalid("The selected PDF file is empty (0 B).")
        }

        val headerText = String(headerBuf, 0, headerCount, Charsets.ISO_8859_1)
          .trimStart('\uFEFF', ' ', '\t', '\r', '\n')

        if (!headerText.startsWith(PDF_MAGIC_PREFIX)) {
          return PdfValidationResult.Invalid(
            "The selected file (\"$safeName\") is not a valid PDF document (missing %PDF- header)."
          )
        }

        var totalBytes = headerCount.toLong()
        if (totalBytes > maxBytes) {
          return PdfValidationResult.Invalid(
            "PDF file exceeds the ${formatFileSize(maxBytes)} limit."
          )
        }
        val copyBuf = ByteArray(READ_BUFFER_BYTES)
        while (true) {
          val read = stream.read(copyBuf)
          if (read == -1) break
          totalBytes += read
          if (totalBytes > maxBytes) {
            return PdfValidationResult.Invalid(
              "PDF file exceeds the ${formatFileSize(maxBytes)} limit."
            )
          }
        }

        val finalSize = reportedSize?.takeIf { it > 0L } ?: totalBytes
        PdfValidationResult.Valid(
          SelectedPdfAttachment(
            uriString = uri.toString(),
            fileName = safeName,
            sizeBytes = finalSize,
            formattedSize = formatFileSize(finalSize),
            mimeType = reportedMime ?: "application/pdf",
            isPdfSignatureVerified = true
          )
        )
      } ?: PdfValidationResult.Invalid(
        "The selected file could not be opened. Please check file accessibility and try again."
      )
    } catch (_: SecurityException) {
      PdfValidationResult.Invalid(
        "Read access to the selected PDF was denied by the storage provider."
      )
    } catch (_: IOException) {
      PdfValidationResult.Invalid(
        "Unable to read the selected PDF file. It may be corrupted or unavailable offline."
      )
    } catch (e: Exception) {
      PdfValidationResult.Invalid(
        "Failed to inspect the selected PDF: ${e.localizedMessage ?: "Unknown error"}"
      )
    }
  }
}

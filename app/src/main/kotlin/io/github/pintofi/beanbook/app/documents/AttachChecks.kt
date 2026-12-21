package io.github.pintofi.beanbook.app.documents

import io.github.pintofi.beanbook.app.Strings
import io.github.pintofi.beanbook.app.R

import java.io.InputStream
import java.io.OutputStream

/**
 * What a file handed to Beanbook has to be before it is copied into the capture folder. Pure, so the rules
 * are tested without a device. Documents are served to Fava on the loopback origin, so a type that can carry
 * script (SVG, HTML) must never get in; the type is checked against the extension the copy will have.
 */
internal object AttachChecks {
    /** The most one attached file may be; a larger one is refused rather than read into memory. */
    const val MAX_BYTES = 25L * 1024 * 1024

    /** The types a shared file may be, each with the extensions that agree with it. */
    private val SHARED = mapOf(
        "image/jpeg" to setOf("jpg", "jpeg"),
        "image/png" to setOf("png"),
        "application/pdf" to setOf("pdf"),
    )

    /**
     * A sentence saying why the file is refused, or null when it may be copied. Only `content://` links are
     * read, and never one of Beanbook's own provider (it would hand a sender's choice of private file to a
     * document). A [shared] file must also be one of the three types, with an extension that matches.
     */
    fun refusal(
        scheme: String?,
        authority: String?,
        ownAuthority: String,
        mime: String?,
        extension: String,
        shared: Boolean,
    ): String? = when {
        scheme != "content" -> Strings.get(R.string.attach_only_other_app)
        authority == ownAuthority -> Strings.get(R.string.attach_belongs_to_beanbook)
        shared && extension !in (SHARED[mime?.lowercase()] ?: emptySet()) ->
            Strings.get(R.string.attach_only_jpeg_png_pdf)
        else -> null
    }

    /** Copies at most [MAX_BYTES]; throws once the source is longer, so the caller can delete the part. */
    fun copyCapped(input: InputStream, output: OutputStream, max: Long = MAX_BYTES): Long {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return total
            total += read
            check(total <= max) {
                Strings.get(R.string.attach_too_large, max / (1024 * 1024))
            }
            output.write(buffer, 0, read)
        }
    }

    private const val BUFFER = 64 * 1024
}

package io.valroot.core.connectors

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Reads and closes a provider response, checking cancellation before each read, including the final read at EOF. */
internal fun InputStream.readBoundedUtf8(
    maxBytes: Int,
    beforeRead: () -> Unit = {},
    tooLarge: () -> Throwable,
): String =
    use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            beforeRead()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > maxBytes) throw tooLarge()
            output.write(buffer, 0, count)
        }
        output.toByteArray().toString(Charsets.UTF_8)
    }

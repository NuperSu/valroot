package io.valroot.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.util.logging.FileHandler
import java.util.logging.Formatter
import java.util.logging.Level
import java.util.logging.LogRecord
import java.util.logging.Logger

/**
 * Failures the desktop app recovers from without telling the user (a refresh that failed, a picker that did not open),
 * written to `valroot0.log` and `valroot1.log` in the cache folder, which keeps two files of up to 1 MB. Only an event name, the error's type
 * and its stack frames are written: error messages can contain request URLs with API keys, addresses or amounts, so they
 * are left out.
 */
internal object DesktopLog {
    const val FILE_NAMES = "valroot0.log and valroot1.log"

    private val logger: Logger = Logger.getLogger("io.valroot.desktop").apply { useParentHandlers = false }

    /** Starts writing to [directory]; without it (or when it cannot be created) nothing is written. */
    fun start(directory: Path) {
        runCatching {
            Files.createDirectories(directory)
            val handler = FileHandler(directory.resolve("valroot%g.log").toString(), MAX_BYTES, FILES, true)
            handler.formatter = LineFormatter
            logger.addHandler(handler)
        }
    }

    /** Records that [event] failed with [failure]; never throws. */
    fun failure(
        event: String,
        failure: Throwable,
    ) {
        runCatching { logger.log(Level.WARNING, event, failure) }
    }

    private object LineFormatter : Formatter() {
        override fun format(record: LogRecord): String =
            buildString {
                append(java.time.Instant.ofEpochMilli(record.millis)).append(' ').append(record.level).append(' ')
                append(record.message).append('\n')
                var cause = record.thrown
                while (cause != null) {
                    append("  ").append(cause::class.java.name).append('\n')
                    cause.stackTrace.take(STACK_FRAMES).forEach { append("    at ").append(it).append('\n') }
                    cause = cause.cause?.takeIf { it !== cause }
                }
            }
    }

    private const val MAX_BYTES = 1_000_000
    private const val FILES = 2
    private const val STACK_FRAMES = 12
}

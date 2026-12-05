package io.valroot.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopLogTest {
    /** A failure is logged by event and type; its message, which can hold a URL with an API key, is not. */
    @Test fun failuresAreLoggedWithoutTheirMessages() {
        val directory = Files.createTempDirectory("valroot-log-")
        DesktopLog.start(directory)
        DesktopLog.failure("Automatic price refresh", IllegalStateException("https://example.test/?x_cg_demo_api_key=CG-secret"))
        val actual = directory.resolve("valroot0.log")
        for (name in DesktopLog.FILE_NAMES.split(" and ")) {
            assertTrue(name.matches(Regex("valroot[01]\\.log")))
        }
        assertTrue(actual.fileName.toString() in DesktopLog.FILE_NAMES)
        val text = Files.readString(actual)
        assertTrue("Automatic price refresh" in text, text)
        assertTrue("java.lang.IllegalStateException" in text, text)
        assertFalse("CG-secret" in text, text)
    }
}

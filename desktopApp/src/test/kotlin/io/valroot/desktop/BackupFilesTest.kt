package io.valroot.desktop

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertEquals

class BackupFilesTest {
    @Test fun anExportReplacesTheFileWholeAndIsReadableOnlyByTheUser() {
        val directory = Files.createTempDirectory("valroot-export-test")
        try {
            val path = directory.resolve("transactions.csv")
            Files.writeString(path, "old")
            writePrivately(path, "date,amount\n".toByteArray())
            assertEquals("date,amount\n", Files.readString(path))
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                Files.getPosixFilePermissions(path),
            )
            assertEquals(listOf("transactions.csv"), Files.list(directory).use { files -> files.map { it.fileName.toString() }.toList() })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}

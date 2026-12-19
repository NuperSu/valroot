package io.valroot.desktop

import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import kotlin.test.Test
import kotlin.test.assertEquals

class BackupFilesTest {
    private fun assertPrivate(path: java.nio.file.Path) {
        if (Files.getFileStore(path).supportsFileAttributeView("posix")) {
            assertEquals(setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE), Files.getPosixFilePermissions(path))
        } else {
            val view = Files.getFileAttributeView(path, java.nio.file.attribute.AclFileAttributeView::class.java)
            kotlin.test.assertTrue(view.acl.isNotEmpty())
            kotlin.test.assertTrue(view.acl.all { it.principal() == view.owner && it.type() == java.nio.file.attribute.AclEntryType.ALLOW })
        }
    }

    @Test fun temporaryFileIsRestrictedBeforeAnyBytesAreWritten() {
        val directory = Files.createTempDirectory("valroot-export-access")
        try {
            if (Files.getFileStore(directory).supportsFileAttributeView("acl")) {
                val view = Files.getFileAttributeView(directory, java.nio.file.attribute.AclFileAttributeView::class.java)
                // Windows' well-known Everyone SID, independent of the display language.
                val everyoneName =
                    com.sun.jna.platform.win32.Advapi32Util
                        .getAccountBySid("S-1-1-0")
                        .name
                val everyone = directory.fileSystem.userPrincipalLookupService.lookupPrincipalByName(everyoneName)
                val inherited =
                    java.nio.file.attribute.AclEntry
                        .newBuilder()
                        .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                        .setPrincipal(everyone)
                        .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission::class.java))
                        .setFlags(java.nio.file.attribute.AclEntryFlag.FILE_INHERIT, java.nio.file.attribute.AclEntryFlag.DIRECTORY_INHERIT)
                        .build()
                view.acl = view.acl + inherited
                val probe = Files.createTempFile(directory, "inherited-", ".tmp")
                val probeView = Files.getFileAttributeView(probe, java.nio.file.attribute.AclFileAttributeView::class.java)
                kotlin.test.assertTrue(probeView.acl.any { it.principal() == everyone })
                Files.delete(probe)
            }
            val temporary = createPrivateExport(directory)
            assertEquals(0L, Files.size(temporary))
            assertPrivate(temporary)
            Files.delete(temporary)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun anExportReplacesTheFileWholeAndIsReadableOnlyByTheUser() {
        val directory = Files.createTempDirectory("valroot-export-test")
        try {
            val path = directory.resolve("transactions.csv")
            Files.writeString(path, "old")
            kotlin.test.assertFailsWith<IllegalStateException> {
                writePrivately(path) { out ->
                    out.write("incomplete".toByteArray())
                    error("Interrupted export")
                }
            }
            assertEquals("old", Files.readString(path))
            writePrivately(path, "date,amount\n".toByteArray())
            assertEquals("date,amount\n", Files.readString(path))
            assertPrivate(path)
            assertEquals(listOf("transactions.csv"), Files.list(directory).use { files -> files.map { it.fileName.toString() }.toList() })
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}

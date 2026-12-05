package io.valroot.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Folders and the privacy-lock store on Linux, macOS and Windows. */
class DesktopPlatformTest {
    private val home = Path.of("/home/someone")

    @Test fun theSystemIsRecognizedByItsName() {
        assertEquals(DesktopOs.MACOS, DesktopOs.current("Mac OS X"))
        assertEquals(DesktopOs.WINDOWS, DesktopOs.current("Windows 11"))
        assertEquals(DesktopOs.LINUX, DesktopOs.current("Linux"))
        assertEquals(DesktopOs.LINUX, DesktopOs.current("FreeBSD"))
    }

    @Test fun eachSystemKeepsDataAndTheSecretKeyInSeparateFolders() {
        // Linux keeps the folders every earlier version used.
        val linux = DesktopPaths.of(DesktopOs.LINUX, home) { null }
        assertEquals(home.resolve(".local/share/valroot"), linux.data)
        assertEquals(home.resolve(".config/valroot/device-secret.key"), linux.secretKey)
        assertEquals(home.resolve(".cache/valroot"), linux.cache)
        val mac = DesktopPaths.of(DesktopOs.MACOS, home) { null }
        assertEquals(home.resolve("Library/Application Support/Valroot/Data"), mac.data)
        assertEquals(home.resolve("Library/Application Support/Valroot/Secrets/device-secret.key"), mac.secretKey)
        assertEquals(home.resolve("Library/Caches/Valroot"), mac.cache)
        val local = Path.of("/c/Users/someone/AppData/Local")
        val windows = DesktopPaths.of(DesktopOs.WINDOWS, home) { if (it == "LOCALAPPDATA") local.toString() else null }
        assertEquals(local.resolve("Valroot/Data"), windows.data)
        assertEquals(local.resolve("Valroot/Secrets/device-secret.key"), windows.secretKey)
        assertEquals(local.resolve("Valroot/Cache"), windows.cache)
        assertEquals(home.resolve("AppData/Local/Valroot/Data"), DesktopPaths.of(DesktopOs.WINDOWS, home) { null }.data)
        for (paths in listOf(linux, mac, windows)) assertFalse(paths.secretKey.startsWith(paths.data))
    }

    /** Reverses the bytes: stands for DPAPI, which only the signed-in Windows user can undo. */
    private object Reversing : DataProtector {
        override fun protect(data: ByteArray) = data.reversedArray()

        override fun unprotect(data: ByteArray) = data.reversedArray()
    }

    private class MemoryKeychain : Keychain {
        val items = mutableMapOf<Pair<String, String>, ByteArray>()

        override fun store(
            service: String,
            account: String,
            secret: ByteArray,
        ) {
            items[service to account] = secret
        }

        override fun find(
            service: String,
            account: String,
        ) = items[service to account]

        override fun delete(
            service: String,
            account: String,
        ) {
            items.remove(service to account)
        }
    }

    private fun withFolder(block: (Path) -> Unit) {
        val directory = Files.createTempDirectory("valroot-platform-lock")
        try {
            block(directory)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test fun windowsKeepsTheVerifierOnlyInProtectedForm() =
        withFolder { directory ->
            val file = directory.resolve("lock-verifier.dpapi")
            val store = SecureLockStore(directory.resolve("lock-verifier"), DpapiVault(file, Reversing))
            store.write("fixture-verifier")
            assertTrue(store.hasLock)
            assertEquals("fixture-verifier", store.read())
            assertFalse(Files.readString(file).contains("fixture-verifier"))
            assertEquals("Windows data protection", store.vaultName)
            // Without the protected file the screen stays locked and the verifier cannot be read.
            Files.delete(file)
            assertFails { store.read() }
            assertTrue(store.hasLock)
            store.remove()
            assertFalse(store.hasLock)
        }

    @Test fun macOsKeepsTheVerifierInTheKeychainPerDataFolder() =
        withFolder { directory ->
            val keychain = MemoryKeychain()
            val store = SecureLockStore(directory.resolve("lock-verifier"), KeychainVault("profile-a", keychain))
            store.write("fixture-verifier")
            assertEquals("fixture-verifier", store.read())
            assertContentEquals("fixture-verifier".toByteArray(), keychain.items.values.single())
            assertNull(KeychainVault("profile-b", keychain).let { runCatching { it.lookup() }.getOrNull() })
            store.remove()
            assertTrue(keychain.items.isEmpty())
            assertFalse(store.hasLock)
        }

    @Test fun aMarkerFromAnotherSystemsStoreIsNotRead() =
        withFolder { directory ->
            val marker = directory.resolve("lock-verifier")
            SecureLockStore(marker, KeychainVault("profile", MemoryKeychain())).write("fixture-verifier")
            val windows = SecureLockStore(marker, DpapiVault(directory.resolve("lock-verifier.dpapi"), Reversing))
            assertTrue(windows.hasLock)
            assertFails { windows.read() }
        }

    /** Runs only on Windows: DPAPI itself. */
    @Test fun windowsDataProtectionRoundTrips() {
        if (DesktopOs.current() != DesktopOs.WINDOWS) return
        val protected = WindowsDataProtector.protect("fixture-verifier".toByteArray())
        assertFalse(String(protected, Charsets.ISO_8859_1).contains("fixture-verifier"))
        assertEquals("fixture-verifier", String(WindowsDataProtector.unprotect(protected)))
    }

    /** Runs only on macOS: the login keychain itself, under a service name used by no real lock. */
    @Test fun macNotificationsReachTheObjectiveCRuntime() {
        if (DesktopOs.current() != DesktopOs.MACOS) return
        // Text survives the trip through NSString, including characters outside ASCII and an empty string.
        for (text in listOf("Portfolio worth 1 000 € · Ünïcode ₿", "")) {
            val string = MacNotifications.string(text)
            try {
                assertEquals(text, MacNotifications.text(string))
            } finally {
                MacNotifications.release(string)
            }
        }
        // The presenter class Valroot registers answers Notification Centre's question through its Kotlin callback.
        val presenters = List(2) { MacNotifications.presenter() }
        try {
            // The second presenter reuses the class the first registered.
            presenters.forEach { assertTrue(MacNotifications.presents(it)) }
        } finally {
            presenters.forEach(MacNotifications::release)
        }
    }

    @Test fun theMacKeychainStoresFindsReplacesAndDeletes() {
        if (DesktopOs.current() != DesktopOs.MACOS) return
        val service = "io.valroot.test.${System.nanoTime()}"
        try {
            MacKeychain.store(service, "account", "first".toByteArray())
            MacKeychain.store(service, "account", "second".toByteArray())
            assertEquals("second", MacKeychain.find(service, "account")?.toString(Charsets.UTF_8))
        } finally {
            MacKeychain.delete(service, "account")
        }
        assertNull(MacKeychain.find(service, "account"))
    }
}

package io.valroot.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.nio.file.Files
import java.nio.file.Path

/** Encrypts data for the signed-in user only. */
internal interface DataProtector {
    fun protect(data: ByteArray): ByteArray

    fun unprotect(data: ByteArray): ByteArray
}

/** Windows' data protection (DPAPI) for the current user: only this Windows account can unprotect the data. */
internal object WindowsDataProtector : DataProtector {
    override fun protect(data: ByteArray): ByteArray = Crypt32Util.cryptProtectData(data)

    override fun unprotect(data: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(data)
}

/**
 * Windows: the verifier encrypted with the user's data protection key (DPAPI) in [file]. Windows derives that key from
 * the account's sign-in password, so the file is unreadable on another account or on a disk read without signing in.
 */
internal class DpapiVault(
    private val file: Path,
    private val protector: DataProtector = WindowsDataProtector,
) : VerifierVault {
    override val marker = "valroot-dpapi-v1"
    override val name = "Windows data protection"

    override fun store(verifier: String) = writePrivately(file, protector.protect(verifier.toByteArray(Charsets.UTF_8)))

    override fun lookup(): String = protector.unprotect(Files.readAllBytes(file)).toString(Charsets.UTF_8)

    override fun clear() {
        Files.deleteIfExists(file)
    }
}

/**
 * macOS: the verifier as a generic password in the user's login keychain, for the data folder [account]. The keychain is
 * encrypted with the account's password, and an item belongs to the app that created it: another app asking for it
 * makes macOS ask the user first.
 */
internal class KeychainVault(
    private val account: String,
    private val keychain: Keychain = MacKeychain,
) : VerifierVault {
    override val marker = "valroot-keychain-v1"
    override val name = "Keychain"

    override fun store(verifier: String) = keychain.store(SERVICE, account, verifier.toByteArray(Charsets.UTF_8))

    override fun lookup(): String =
        requireNotNull(keychain.find(SERVICE, account)) {
            "No privacy lock in the keychain"
        }.toString(Charsets.UTF_8)

    override fun clear() = keychain.delete(SERVICE, account)

    private companion object {
        const val SERVICE = "io.valroot.privacy-lock"
    }
}

/** Generic passwords in a keychain. */
internal interface Keychain {
    fun store(
        service: String,
        account: String,
        secret: ByteArray,
    )

    fun find(
        service: String,
        account: String,
    ): ByteArray?

    fun delete(
        service: String,
        account: String,
    )
}

/** The user's default keychain through the Security framework. */
internal object MacKeychain : Keychain {
    private const val ITEM_NOT_FOUND = -25300

    @Suppress("FunctionName")
    private interface Security : Library {
        fun SecKeychainAddGenericPassword(
            keychain: Pointer?,
            serviceNameLength: Int,
            serviceName: ByteArray,
            accountNameLength: Int,
            accountName: ByteArray,
            passwordLength: Int,
            passwordData: ByteArray,
            itemRef: PointerByReference?,
        ): Int

        fun SecKeychainFindGenericPassword(
            keychainOrArray: Pointer?,
            serviceNameLength: Int,
            serviceName: ByteArray,
            accountNameLength: Int,
            accountName: ByteArray,
            passwordLength: IntByReference?,
            passwordData: PointerByReference?,
            itemRef: PointerByReference?,
        ): Int

        fun SecKeychainItemModifyAttributesAndData(
            itemRef: Pointer,
            attrList: Pointer?,
            length: Int,
            data: ByteArray,
        ): Int

        fun SecKeychainItemDelete(itemRef: Pointer): Int

        fun SecKeychainItemFreeContent(
            attrList: Pointer?,
            data: Pointer?,
        ): Int
    }

    @Suppress("FunctionName")
    private interface CoreFoundation : Library {
        fun CFRelease(reference: Pointer)
    }

    private val security by lazy { Native.load("Security", Security::class.java) }
    private val coreFoundation by lazy { Native.load("CoreFoundation", CoreFoundation::class.java) }

    /** The item for [service] and [account], or null; the caller releases it. */
    private fun item(
        service: ByteArray,
        account: ByteArray,
        length: IntByReference? = null,
        data: PointerByReference? = null,
    ): Pointer? {
        val reference = PointerByReference()
        val status = security.SecKeychainFindGenericPassword(null, service.size, service, account.size, account, length, data, reference)
        if (status == ITEM_NOT_FOUND) return null
        check(status == 0) { "Keychain unavailable ($status)" }
        return reference.value
    }

    override fun store(
        service: String,
        account: String,
        secret: ByteArray,
    ) {
        val serviceBytes = service.toByteArray(Charsets.UTF_8)
        val accountBytes = account.toByteArray(Charsets.UTF_8)
        val existing = item(serviceBytes, accountBytes)
        val status =
            if (existing != null) {
                try {
                    security.SecKeychainItemModifyAttributesAndData(existing, null, secret.size, secret)
                } finally {
                    coreFoundation.CFRelease(existing)
                }
            } else {
                security.SecKeychainAddGenericPassword(
                    null,
                    serviceBytes.size,
                    serviceBytes,
                    accountBytes.size,
                    accountBytes,
                    secret.size,
                    secret,
                    null,
                )
            }
        check(status == 0) { "Keychain unavailable ($status)" }
    }

    override fun find(
        service: String,
        account: String,
    ): ByteArray? {
        val length = IntByReference()
        val data = PointerByReference()
        val item = item(service.toByteArray(Charsets.UTF_8), account.toByteArray(Charsets.UTF_8), length, data) ?: return null
        try {
            return data.value.getByteArray(0, length.value)
        } finally {
            security.SecKeychainItemFreeContent(null, data.value)
            coreFoundation.CFRelease(item)
        }
    }

    override fun delete(
        service: String,
        account: String,
    ) {
        val item = item(service.toByteArray(Charsets.UTF_8), account.toByteArray(Charsets.UTF_8)) ?: return
        try {
            check(security.SecKeychainItemDelete(item) == 0) { "Keychain unavailable" }
        } finally {
            coreFoundation.CFRelease(item)
        }
    }
}

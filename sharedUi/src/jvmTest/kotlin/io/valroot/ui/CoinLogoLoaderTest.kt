package io.valroot.ui

import kotlinx.coroutines.runBlocking
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CoinLogoLoaderTest {
    private val url = "https://coin-images.coingecko.com/coins/images/1/small/bitcoin.png"

    private fun png(): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_ARGB), "png", it) }.toByteArray()

    @Test fun downloadsOnceCachesInTheFolderAndNeverFetchesOtherHosts() {
        val folder = Files.createTempDirectory("valroot-logos").toFile()
        try {
            runBlocking {
                val requested = mutableListOf<String>()
                val loader = CoinLogoLoader(FileLogoStore(folder)) { target, _ -> png().also { requested += target } }
                assertNotNull(loader.load(url))
                assertNotNull(loader.load(url))
                assertNull(loader.load("https://evil.example/coins/images/1/small/bitcoin.png"))
                assertEquals(listOf(url), requested)
                // A new launch finds the logo in the cache folder without a request; only the finished file remains.
                val next = CoinLogoLoader(FileLogoStore(folder)) { _, _ -> error("not requested") }
                assertNotNull(next.load(url))
                assertEquals(1, folder.listFiles()!!.size)
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aFailedLogoIsNotRetriedInTheSameSessionOrSaved() {
        val folder = Files.createTempDirectory("valroot-logos").toFile()
        try {
            runBlocking {
                var calls = 0
                val loader =
                    CoinLogoLoader(FileLogoStore(folder)) { _, _ ->
                        calls++
                        byteArrayOf(1, 2, 3)
                    }
                assertNull(loader.load(url))
                assertNull(loader.load(url))
                assertEquals(1, calls)
                assertTrue(folder.listFiles()!!.isEmpty())
            }
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test fun aLogoOlderThanThirtyDaysCountsAsMissing() {
        val folder = Files.createTempDirectory("valroot-logos").toFile()
        try {
            var now = 1_800_000_000_000L
            val store = FileLogoStore(folder, { now })
            store.write(url, byteArrayOf(1, 2, 3))
            folder.listFiles()!!.single().setLastModified(now)
            assertContentEquals(byteArrayOf(1, 2, 3), store.read(url))
            now += 30L * 86_400_000L
            assertNull(store.read(url))
            // Without a folder nothing is kept.
            logoStore(null).write(url, byteArrayOf(1))
            assertNull(logoStore(null).read(url))
        } finally {
            folder.deleteRecursively()
        }
    }
}

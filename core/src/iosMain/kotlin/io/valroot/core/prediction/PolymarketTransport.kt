package io.valroot.core.prediction

actual val predictionTransportAvailable = false

internal actual fun polymarketGet(path: String): String = error("Polymarket transport is not available on this platform.")

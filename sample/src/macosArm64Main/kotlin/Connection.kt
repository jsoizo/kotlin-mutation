package sample

actual fun isFastConnection(latency: Int): Boolean = latency < 100

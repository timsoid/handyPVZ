package dev.handypvz.adb

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope

/** Read the package manager's response while sending: adbd can close immediately after success. */
internal suspend fun transferApk(
    apk: InputStream,
    output: OutputStream,
    response: InputStream,
    size: Long,
    onProgress: (Int) -> Unit
): String = supervisorScope {
    val reply = async(Dispatchers.IO) { runInterruptible { readInstallReply(response) } }
    var writeError: IOException? = null
    try {
        val buf = ByteArray(32 * 1024)
        var sent = 0L
        var lastPercent = -1
        while (true) {
            val n = apk.read(buf)
            if (n < 0) break
            output.write(buf, 0, n)
            sent += n
            val percent = (sent * 100 / size).toInt()
            if (percent != lastPercent) {
                lastPercent = percent
                onProgress(percent)
            }
        }
        output.flush()
    } catch (e: IOException) {
        // A final flush can race with the remote close; only an explicit Success confirms install.
        writeError = e
    }
    val text = try {
        reply.await()
    } catch (e: IOException) {
        throw writeError ?: e
    }
    if (text.isBlank() && writeError != null) throw writeError
    text
}

internal fun installReplySucceeded(reply: String): Boolean =
    reply.lineSequence().any { it.trim() == "Success" }

private fun readInstallReply(input: InputStream): String {
    val result = ByteArrayOutputStream()
    try {
        input.copyTo(result)
    } catch (e: IOException) {
        // libadb may throw on close rather than return EOF, even after delivering the response.
        if (result.size() == 0) throw e
    }
    return result.toString(Charsets.UTF_8.name())
}

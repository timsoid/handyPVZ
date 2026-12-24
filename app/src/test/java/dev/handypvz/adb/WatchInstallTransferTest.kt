package dev.handypvz.adb

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchInstallTransferTest {
    @Test
    fun `success response survives remote close during final flush`() = runBlocking {
        val response = PipedInputStream()
        val remote = PipedOutputStream(response)
        val output = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun flush() {
                remote.write("Success\n".toByteArray())
                remote.close()
                throw IOException("Stream closed")
            }
        }
        val progress = mutableListOf<Int>()
        val reply = transferApk(ByteArrayInputStream(ByteArray(100)), output, response, 100) { progress += it }
        assertTrue(installReplySucceeded(reply))
        assertEquals(listOf(100), progress)
    }

    @Test
    fun `package manager failure is retained when flush fails`() = runBlocking {
        val response = PipedInputStream()
        val remote = PipedOutputStream(response)
        val output = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun flush() {
                remote.write("Failure [INSTALL_FAILED_UPDATE_INCOMPATIBLE]\n".toByteArray())
                remote.close()
                throw IOException("Stream closed")
            }
        }
        val reply = transferApk(ByteArrayInputStream(byteArrayOf(1)), output, response, 1) { }
        assertFalse(installReplySucceeded(reply))
        assertTrue(reply.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE"))
    }

    @Test
    fun `premature close without a reply is not success`() = runBlocking {
        val output = object : OutputStream() {
            override fun write(value: Int) = Unit
            override fun flush(): Unit = throw IOException("Stream closed")
        }
        val result = runCatching {
            transferApk(ByteArrayInputStream(byteArrayOf(1)), output, ByteArrayInputStream(byteArrayOf()), 1) { }
        }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test
    fun `success response is kept when read throws on close`() = runBlocking {
        val input = object : InputStream() {
            private val bytes = "Success\n".toByteArray()
            private var delivered = false
            override fun read(): Int = throw UnsupportedOperationException()
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (delivered) throw IOException("Stream closed.")
                delivered = true
                bytes.copyInto(buffer, offset)
                return bytes.size
            }
        }
        val reply = transferApk(ByteArrayInputStream(byteArrayOf(1)), object : OutputStream() {
            override fun write(value: Int) = Unit
        }, input, 1) { }
        assertTrue(installReplySucceeded(reply))
        assertFalse(installReplySucceeded("Failure [not Success]"))
    }
}

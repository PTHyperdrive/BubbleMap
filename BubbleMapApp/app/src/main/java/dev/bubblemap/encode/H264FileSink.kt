package dev.bubblemap.encode

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream

/** Writes an Annex-B .h264 file (SPS/PPS repeated before every IDR) for checking the stream off-device. */
class H264FileSink(val file: File) : BubbleSink {
    private val out = BufferedOutputStream(FileOutputStream(file))
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    @Volatile private var closed = false

    override fun onConfig(sps: ByteArray, pps: ByteArray) {
        this.sps = sps
        this.pps = pps
    }

    override fun onFrame(nals: List<ByteArray>, ptsUs: Long, keyFrame: Boolean) {
        if (closed) return
        if (keyFrame && nals.none { Nal.type(it) == 7 }) {
            sps?.let { write(it) }
            pps?.let { write(it) }
        }
        nals.forEach { write(it) }
    }

    private fun write(nal: ByteArray) {
        out.write(START)
        out.write(nal)
    }

    override fun close() {
        if (closed) return
        closed = true
        runCatching { out.flush() }
        runCatching { out.close() }
    }

    private companion object {
        val START = byteArrayOf(0, 0, 0, 1)
    }
}

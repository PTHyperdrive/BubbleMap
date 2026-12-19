package dev.bubblemap.encode

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import dev.bubblemap.BubbleSpec

/** Receives the encoded stream as NAL units (no start codes). */
interface BubbleSink {
    fun onConfig(sps: ByteArray, pps: ByteArray) {}
    fun onFrame(nals: List<ByteArray>, ptsUs: Long, keyFrame: Boolean)
    fun close() {}
}

object Nal {
    fun type(nal: ByteArray): Int = if (nal.isEmpty()) -1 else nal[0].toInt() and 0x1f

    /** Splits an Annex-B buffer into NAL payloads. */
    fun split(buf: ByteArray): List<ByteArray> {
        val out = ArrayList<ByteArray>(4)
        var start = -1
        var i = 0
        val end = buf.size
        while (i + 3 <= end) {
            val sc = when {
                buf[i] == Z && buf[i + 1] == Z && buf[i + 2] == O -> 3
                i + 4 <= end && buf[i] == Z && buf[i + 1] == Z && buf[i + 2] == Z && buf[i + 3] == O -> 4
                else -> 0
            }
            if (sc > 0) {
                if (start >= 0 && i > start) out += buf.copyOfRange(start, i)
                start = i + sc
                i = start
            } else {
                i++
            }
        }
        if (start >= 0 && start < end) out += buf.copyOfRange(start, end)
        if (start < 0 && end > 0) out += buf.copyOf()
        return out
    }

    private const val Z: Byte = 0
    private const val O: Byte = 1
}

/** Surface-input H.264 encoder configured exactly like the official app's Bubble cast. */
class BubbleEncoder(private val sink: BubbleSink) {
    private val thread = HandlerThread("bubble-enc").apply { start() }
    private val handler = Handler(thread.looper)
    private var codec: MediaCodec? = null
    lateinit var inputSurface: Surface
        private set

    @Volatile var frames = 0L; private set
    @Volatile var bytes = 0L; private set
    @Volatile var keyFrames = 0L; private set
    @Volatile var maxNal = 0; private set
    @Volatile var codecName = ""; private set

    fun start() {
        val size = BubbleSpec.SIZE
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, size, size).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BubbleSpec.BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, BubbleSpec.FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, BubbleSpec.IFRAME_INTERVAL_S)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
            setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // Virtual displays only produce frames on change; keep the stream alive at full rate.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / BubbleSpec.FPS)
        }
        val c = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        codecName = c.name
        c.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(codec: MediaCodec, index: Int) = Unit

            override fun onOutputBufferAvailable(codec: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                val buf = runCatching { codec.getOutputBuffer(index) }.getOrNull()
                if (buf != null && info.size > 0) {
                    val data = ByteArray(info.size)
                    buf.position(info.offset)
                    buf.get(data, 0, info.size)
                    val nals = Nal.split(data)
                    if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                        val sps = nals.firstOrNull { Nal.type(it) == 7 }
                        val pps = nals.firstOrNull { Nal.type(it) == 8 }
                        if (sps != null && pps != null) sink.onConfig(sps, pps)
                    } else {
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        frames++
                        if (key) keyFrames++
                        bytes += info.size
                        nals.forEach { if (it.size > maxNal) maxNal = it.size }
                        sink.onFrame(nals, info.presentationTimeUs, key)
                    }
                }
                runCatching { codec.releaseOutputBuffer(index, false) }
            }

            override fun onError(codec: MediaCodec, e: MediaCodec.CodecException) {
                android.util.Log.e("BubbleEncoder", "codec error", e)
            }

            override fun onOutputFormatChanged(codec: MediaCodec, format: MediaFormat) = Unit
        }, handler)
        c.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = c.createInputSurface()
        c.start()
        codec = c
    }

    fun requestKeyFrame() {
        codec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    fun stop() {
        val c = codec ?: return
        codec = null
        handler.post {
            runCatching { c.stop() }
            runCatching { c.release() }
            runCatching { inputSurface.release() }
            sink.close()
        }
        thread.quitSafely()
    }

    fun summary(): String =
        "$codecName  ${frames}f  key=$keyFrames  ${bytes / 1024} KiB  maxNAL=$maxNal" +
            (if (maxNal > BubbleSpec.NAL_LIMIT) "  (!> ${BubbleSpec.NAL_LIMIT})" else "")
}

package com.patrick.underlay.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decoded, engine-rate stereo PCM stored as 16-bit shorts (half the memory of
 * floats). Frames = left.size = right.size. The mixer converts to float on read.
 */
class DecodedPcm(val left: ShortArray, val right: ShortArray)

/**
 * Decodes a compressed audio file (Opus/Ogg/AAC/whatever the platform supports)
 * to in-memory float PCM at [SAMPLE_RATE], stereo. Done once at load time; the
 * result is cached and looped by [FileSource].
 */
object PcmDecoder {

    /**
     * Hard cap on how much audio is loaded into memory. Decoded stereo float is
     * ~20 MB/min, and looping is seamless anyway, so there's no reason to hold
     * more than a few minutes. A longer file just has its first stretch used.
     */
    const val MAX_DECODE_SECONDS = 90 // plenty for a seamless loop; keeps memory small

    fun decode(context: Context, uri: Uri): DecodedPcm? =
        decodeFrom { it.setDataSource(context, uri, null) }

    /** Decode a bundled asset such as "sounds/Airplane.m4a". */
    fun decodeAsset(context: Context, assetPath: String): DecodedPcm? {
        // The AssetFileDescriptor must stay OPEN for the whole decode — the
        // extractor reads from it lazily. Closing it early (e.g. via .use) makes
        // decoding silently fail. It is closed in decodeFrom's finally block.
        val afd = try { context.assets.openFd(assetPath) } catch (_: Throwable) { return null }
        return decodeFrom(closeAfter = afd) {
            it.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
        }
    }

    private fun decodeFrom(
        closeAfter: java.io.Closeable? = null,
        extractorFor: (MediaExtractor) -> Unit,
    ): DecodedPcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractorFor(extractor)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                    ?.startsWith("audio/") == true
            } ?: return null

            extractor.selectTrack(trackIndex)
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME) ?: return null

            var srcRate = inFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var srcChannels = inFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inFormat, null, null, 0)
            codec.start()

            val pcm = ByteArrayOutputStream()
            val info = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            val timeoutUs = 10_000L

            while (!sawOutputEos) {
                if (!sawInputEos) {
                    val inIndex = codec.dequeueInputBuffer(timeoutUs)
                    if (inIndex >= 0) {
                        val inBuf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(inBuf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(
                                inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            sawInputEos = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    outIndex >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIndex)!!
                        if (info.size > 0) {
                            val chunk = ByteArray(info.size)
                            outBuf.position(info.offset)
                            outBuf.get(chunk, 0, info.size)
                            pcm.write(chunk)
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        val capBytes = MAX_DECODE_SECONDS.toLong() * srcRate * srcChannels * 2
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 ||
                            pcm.size() >= capBytes
                        ) {
                            sawOutputEos = true
                        }
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val f = codec.outputFormat
                        srcRate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        srcChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    }
                }
            }

            if (pcm.size() == 0) return null
            return toStereoEngineRate(pcm.toByteArray(), srcRate, srcChannels)
        } catch (t: Throwable) {
            return null
        } finally {
            try { codec?.stop() } catch (_: Throwable) {}
            try { codec?.release() } catch (_: Throwable) {}
            extractor.release()
            try { closeAfter?.close() } catch (_: Throwable) {}
        }
    }

    /**
     * 16-bit PCM bytes -> stereo short, resampled (linear) to the engine rate.
     * Reads source samples straight from the byte-backed ShortBuffer, so only
     * the (small) output arrays are allocated — no intermediate float copies.
     */
    private fun toStereoEngineRate(bytes: ByteArray, srcRate: Int, channels: Int): DecodedPcm {
        val src = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val srcFrames = src.limit() / channels

        fun srcL(f: Int): Short = src.get(f * channels)
        fun srcR(f: Int): Short = if (channels >= 2) src.get(f * channels + 1) else src.get(f * channels)

        if (srcRate == SAMPLE_RATE) {
            val l = ShortArray(srcFrames)
            val r = ShortArray(srcFrames)
            for (f in 0 until srcFrames) { l[f] = srcL(f); r[f] = srcR(f) }
            return DecodedPcm(l, r)
        }

        val ratio = SAMPLE_RATE.toDouble() / srcRate
        val outFrames = (srcFrames * ratio).toInt().coerceAtLeast(1)
        val ol = ShortArray(outFrames)
        val or = ShortArray(outFrames)
        for (j in 0 until outFrames) {
            val srcPos = j / ratio
            val i0 = srcPos.toInt().coerceIn(0, srcFrames - 1)
            val i1 = (i0 + 1).coerceAtMost(srcFrames - 1)
            val frac = (srcPos - i0).toFloat()
            ol[j] = (srcL(i0) + (srcL(i1) - srcL(i0)) * frac).toInt().toShort()
            or[j] = (srcR(i0) + (srcR(i1) - srcR(i0)) * frac).toInt().toShort()
        }
        return DecodedPcm(ol, or)
    }
}

package com.soundid.saver.engine

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteOrder

/**
 * Pure Android SDK hardware-accelerated audio decoder using MediaExtractor + MediaCodec.
 *
 * Decodes M4A (AAC), MP4 (AAC), WebM (Opus/Vorbis), and MP3 straight to 16 kHz interleaved
 * signed 16-bit little-endian PCM (stereo when available so Mid/Side L-R vocal cancellation
 * can strip voiceover/commentary). Zero external binary or LD_LIBRARY_PATH dependencies!
 */
object NativeAudioDecoder {

    data class DecodeResult(
        val ok: Boolean,
        val channels: Int,
        val sampleCount: Long,
        val error: String? = null
    )

    fun decodeToPcm(
        inputFile: File,
        outputPcm: File,
        targetSampleRate: Int = ShazamSignature.SAMPLE_RATE,
        maxSec: Long = 600L
    ): DecodeResult {
        var extractor: MediaExtractor? = null
        var codec: MediaCodec? = null
        var outStream: BufferedOutputStream? = null

        try {
            if (!inputFile.exists() || inputFile.length() < 1024L) {
                return DecodeResult(false, 0, 0L, "Downloaded audio file is empty")
            }

            extractor = MediaExtractor().apply {
                setDataSource(inputFile.absolutePath)
            }

            var audioTrackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    audioTrackIndex = i
                    trackFormat = fmt
                    break
                }
            }

            if (audioTrackIndex < 0 || trackFormat == null) {
                return DecodeResult(false, 0, 0L, "No audio track found in downloaded file")
            }

            val mime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            extractor.selectTrack(audioTrackIndex)

            var srcRate = runCatching { trackFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(48000)
            var srcChannels = runCatching { trackFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(2).coerceAtLeast(1)
            val outChannels = if (srcChannels >= 2) 2 else 1
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(trackFormat, null, null, 0)
                start()
            }

            outStream = BufferedOutputStream(FileOutputStream(outputPcm), 64 * 1024)
            val info = MediaCodec.BufferInfo()
            var inputEos = false
            var outputEos = false
            var wroteFrames = 0L
            val maxOutFrames = targetSampleRate * maxSec

            // Resampling state (2-pole anti-aliasing low-pass at ~6.5 kHz + linear interpolation)
            var ratio = srcRate.toDouble() / targetSampleRate.toDouble()
            var phase = 0.0
            var havePrev = false
            var prevL = 0f
            var prevR = 0f
            // Cascaded 2-pole low-pass filter prevents frequencies >8 kHz (gunshots/hi-hats/sibilance)
            // from aliasing straight down into the 250–5500 Hz Shazam recognition band!
            var lpAlpha = 1f
            fun updateAntiAliasFilter(inRate: Int) {
                if (inRate > targetSampleRate) {
                    val cutoffHz = (targetSampleRate * 0.40).coerceAtMost(6500.0) // ~6.4 kHz for 16 kHz output
                    val rc = 1.0 / (2.0 * kotlin.math.PI * cutoffHz)
                    val dt = 1.0 / inRate.toDouble()
                    lpAlpha = (dt / (rc + dt)).toFloat().coerceIn(0.05f, 1f)
                } else {
                    lpAlpha = 1f
                }
            }
            updateAntiAliasFilter(srcRate)
            var lp1L = 0f; var lp2L = 0f
            var lp1R = 0f; var lp2R = 0f
            val writeBuf = ByteArray(16 * 1024)
            var writePos = 0

            fun flushWriteBuf() {
                if (writePos > 0) {
                    outStream?.write(writeBuf, 0, writePos)
                    writePos = 0
                }
            }

            fun emitFrame(l: Float, r: Float) {
                if (wroteFrames >= maxOutFrames) return
                val sL = l.toInt().coerceIn(-32768, 32767)
                if (writePos + 4 > writeBuf.size) flushWriteBuf()
                writeBuf[writePos++] = (sL and 0xFF).toByte()
                writeBuf[writePos++] = ((sL ushr 8) and 0xFF).toByte()
                if (outChannels == 2) {
                    val sR = r.toInt().coerceIn(-32768, 32767)
                    writeBuf[writePos++] = (sR and 0xFF).toByte()
                    writeBuf[writePos++] = ((sR ushr 8) and 0xFF).toByte()
                }
                wroteFrames++
            }

            val maxTimeUs = maxSec * 1_000_000L

            while (!outputEos && wroteFrames < maxOutFrames) {
                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(10_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            val sampleTimeUs = extractor.sampleTime
                            if (sampleSize < 0 || (sampleTimeUs > maxTimeUs && sampleTimeUs > 0L)) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs.coerceAtLeast(0L), 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(info, 10_000L)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val outFmt = codec.outputFormat
                        srcRate = runCatching { outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) }.getOrDefault(srcRate)
                        srcChannels = runCatching { outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) }.getOrDefault(srcChannels).coerceAtLeast(1)
                        pcmEncoding = if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            runCatching { outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING) }.getOrDefault(AudioFormat.ENCODING_PCM_16BIT)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        ratio = srcRate.toDouble() / targetSampleRate.toDouble()
                        updateAntiAliasFilter(srcRate)
                    }
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val isFloat = pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT
                            val frameBytes = srcChannels * (if (isFloat) 4 else 2)
                            val framesInChunk = info.size / frameBytes

                            for (f in 0 until framesInChunk) {
                                val rawL: Float
                                val rawR: Float
                                if (isFloat) {
                                    rawL = outBuf.float * 32767f
                                    rawR = if (srcChannels >= 2) outBuf.float * 32767f else rawL
                                    for (skip in 2 until srcChannels) outBuf.float
                                } else {
                                    rawL = outBuf.short.toFloat()
                                    rawR = if (srcChannels >= 2) outBuf.short.toFloat() else rawL
                                    for (skip in 2 until srcChannels) outBuf.short
                                }

                                // 2-pole anti-aliasing low-pass before decimation
                                val curL: Float
                                val curR: Float
                                if (lpAlpha < 0.99f) {
                                    lp1L += lpAlpha * (rawL - lp1L)
                                    lp2L += lpAlpha * (lp1L - lp2L)
                                    lp1R += lpAlpha * (rawR - lp1R)
                                    lp2R += lpAlpha * (lp1R - lp2R)
                                    curL = lp2L
                                    curR = lp2R
                                } else {
                                    curL = rawL
                                    curR = rawR
                                }

                                if (!havePrev) {
                                    prevL = curL
                                    prevR = curR
                                    havePrev = true
                                    continue
                                }

                                if (srcRate == targetSampleRate) {
                                    emitFrame(curL, curR)
                                } else {
                                    while (phase < 1.0 && wroteFrames < maxOutFrames) {
                                        val frac = phase.toFloat()
                                        val l = prevL + (curL - prevL) * frac
                                        val r = prevR + (curR - prevR) * frac
                                        emitFrame(l, r)
                                        phase += ratio
                                    }
                                    phase -= 1.0
                                }
                                prevL = curL
                                prevR = curR
                            }
                        }
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputEos = true
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                    }
                }
            }

            flushWriteBuf()
            outStream?.flush()
            return if (wroteFrames >= targetSampleRate * 2L) {
                DecodeResult(true, outChannels, wroteFrames, null)
            } else {
                DecodeResult(false, outChannels, wroteFrames, "Audio decoded too short (${wroteFrames / targetSampleRate}s)")
            }
        } catch (e: Throwable) {
            return DecodeResult(false, 0, 0L, e.message?.take(120) ?: "MediaCodec decode error")
        } finally {
            runCatching { outStream?.close() }
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor?.release() }
        }
    }
}

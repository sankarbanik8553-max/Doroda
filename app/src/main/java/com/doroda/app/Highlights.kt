package com.doroda.app

import android.content.Context
import android.media.*
import android.net.Uri
import org.json.JSONArray
import java.nio.ByteOrder
import kotlin.math.sqrt

data class Clip(val start: Int, val end: Int, val score: Double, val why: String)

object Highlights {
    /** Picks the best non-overlapping windows from a per-second score. */
    fun pick(scores: DoubleArray, length: Int, why: String, count: Int = 6): List<Clip> {
        if (scores.isEmpty()) return emptyList()
        val len = minOf(length, scores.size)
        val sums = DoubleArray(scores.size - len + 1)
        var s = 0.0
        for (i in 0 until len) s += scores[i]
        for (i in sums.indices) {
            sums[i] = s / len
            if (i + len < scores.size) s += scores[i + len] - scores[i]
        }
        val max = sums.maxOrNull()!!.coerceAtLeast(1e-9)
        val out = mutableListOf<Clip>()
        for (i in sums.indices.sortedByDescending { sums[it] }) {
            if (out.none { i < it.end && i + len > it.start }) out.add(Clip(i, i + len, sums[i] / max * 100, why))
            if (out.size == count) break
        }
        return out
    }

    /** YouTube "Most replayed" data, when yt-dlp returns it. */
    fun fromHeatmap(map: JSONArray, duration: Int): DoubleArray {
        val out = DoubleArray(duration)
        for (i in 0 until map.length()) {
            val p = map.getJSONObject(i)
            val a = p.getDouble("start_time").toInt()
            val b = p.getDouble("end_time").toInt()
            for (t in a..b) if (t in out.indices) out[t] = p.getDouble("value")
        }
        return out
    }

    /** Loudness per second: laughter, cheering and excited speech score high. */
    fun loudness(ctx: Context, uri: Uri): DoubleArray {
        val ex = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            ex.setDataSource(ctx, uri, null)
            val track = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/")
            } ?: error("This file has no audio track")
            val format = ex.getTrackFormat(track)
            ex.selectTrack(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            val sum = HashMap<Int, Double>()
            val n = HashMap<Int, Int>()
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val size = ex.readSampleData(codec.getInputBuffer(i)!!, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, size, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    val buf = codec.getOutputBuffer(o)!!
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    val pcm = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                    var total = 0.0
                    var count = 0
                    var k = 0
                    while (k < pcm.limit()) {
                        val v = pcm.get(k) / 32768.0
                        total += v * v
                        count++
                        k += 8
                    }
                    val sec = (info.presentationTimeUs / 1_000_000).toInt()
                    sum[sec] = (sum[sec] ?: 0.0) + total
                    n[sec] = (n[sec] ?: 0) + count
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            val last = sum.keys.maxOrNull() ?: return DoubleArray(0)
            return DoubleArray(last + 1) { sqrt((sum[it] ?: 0.0) / maxOf(n[it] ?: 1, 1)) }
        } finally {
            codec?.release()
            ex.release()
        }
    }
}

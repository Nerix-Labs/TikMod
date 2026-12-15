package com.mts.tikmod

import com.mts.tikmod.utils.FlvRemuxer
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs a real TikTok LIVE FLV dump through the recorder pipeline (Reader -> Writer -> toMp4).
 * Provide the input with env TIKMOD_FLV and the output folder with TIKMOD_OUT; skipped otherwise.
 */
class FlvRemuxerTest {
    @Test
    fun remuxRealLiveDump() {
        val inPath = System.getenv("TIKMOD_FLV")
        assumeTrue("TIKMOD_FLV not set", !inPath.isNullOrBlank())
        val outDir = File(System.getenv("TIKMOD_OUT") ?: System.getProperty("java.io.tmpdir")).apply { mkdirs() }

        // 1. Simulate the network recorder, including a reconnect halfway through.
        val clean = File(outDir, "clean.flv")
        val tags = File(inPath).inputStream().use { ins ->
            val r = FlvRemuxer.Reader(ins); r.readHeader()
            generateSequence { r.next() }.toList()
        }
        clean.outputStream().buffered().use { out ->
            val w = FlvRemuxer.Writer(out, hasAudio = true, hasVideo = true)
            w.startSegment()
            val half = tags.size / 2
            tags.take(half).forEach { w.write(it) }
            w.startSegment() // reconnect: new connection re-sends configs, clock unrelated
            tags.filter { it.isConfig || it.isScript }.forEach { w.write(it) }
            tags.drop(half).forEach { w.write(FlvRemuxer.Tag(it.type, it.timestamp + 900_000, it.body)) }
            println("clean FLV duration=${w.durationMs}ms bytes=${w.bytes}")
            assertTrue(w.durationMs in 1000..600_000)
        }

        // 2. Remux to MP4.
        val res = FlvRemuxer.toMp4(clean, outDir)
        val target = File(outDir, "out.mp4"); target.delete(); res.file.renameTo(target)
        println("mp4=${target.absolutePath} duration=${res.durationMs}ms size=${target.length()} video=${res.hasVideo}")
        assertTrue(target.length() > 100_000)
    }

    /** A recording that is cut off mid-tag (process killed) and then continued into the same file. */
    @Test
    fun resumeInterruptedRecording() {
        val inPath = System.getenv("TIKMOD_FLV")
        assumeTrue("TIKMOD_FLV not set", !inPath.isNullOrBlank())
        val outDir = File(System.getenv("TIKMOD_OUT") ?: System.getProperty("java.io.tmpdir")).apply { mkdirs() }
        val tags = File(inPath).inputStream().use { ins ->
            val r = FlvRemuxer.Reader(ins); r.readHeader()
            generateSequence { r.next() }.toList()
        }
        val half = tags.size / 2
        val file = File(outDir, "resume.flv")

        // 1. First run: half the stream, then the process "dies" in the middle of writing a tag.
        var firstMs = 0L
        file.outputStream().buffered().use { out ->
            val w = FlvRemuxer.Writer(out, hasAudio = true, hasVideo = true)
            w.startSegment()
            tags.take(half).forEach { w.write(it) }
            firstMs = w.durationMs
        }
        java.io.FileOutputStream(file, true).use { it.write(byteArrayOf(9, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 1, 2, 3)) } // torn tag

        // 2. Second run: repair, then append a new connection (configs re-sent, unrelated clock).
        val existing = FlvRemuxer.prepareForAppend(file)!!
        println("existing duration=${existing.durationMs}ms bytes=${existing.bytes} (first run ${firstMs}ms)")
        assertTrue(kotlin.math.abs(existing.durationMs - firstMs) < 200)
        var totalMs = 0L
        java.io.FileOutputStream(file, true).buffered().use { out ->
            val w = FlvRemuxer.Writer(out, existing.hasAudio, existing.hasVideo, existing)
            w.startSegment()
            tags.filter { it.isConfig || it.isScript }.forEach { w.write(it) }
            tags.drop(half).forEach { w.write(FlvRemuxer.Tag(it.type, it.timestamp + 5_000_000, it.body)) }
            totalMs = w.durationMs
        }
        println("after resume duration=${totalMs}ms")
        assertTrue(totalMs > firstMs + 1000)

        // 3. The combined file is one valid recording.
        val res = FlvRemuxer.toMp4(file, outDir)
        val target = File(outDir, "resume.mp4"); target.delete(); res.file.renameTo(target)
        println("mp4 duration=${res.durationMs}ms size=${target.length()}")
        assertTrue(kotlin.math.abs(res.durationMs - totalMs) < 1500)
    }

    /**
     * The streamer's encoder restarts mid-LIVE with new parameter sets (or a reconnect lands on another quality):
     * the new config must reach the file, and the MP4 must carry the new SPS/PPS in front of the next key frame.
     */
    @Test
    fun videoConfigChangeMidStream() {
        fun avcC(sps: ByteArray, pps: ByteArray) = byteArrayOf(1, 0x64, 0, 0x1f, 0xFF.toByte(), 0xE1.toByte(), 0, sps.size.toByte()) + sps +
            byteArrayOf(1, 0, pps.size.toByte()) + pps
        fun cfgTag(c: ByteArray) = FlvRemuxer.Tag(9, 0, byteArrayOf(0x17, 0, 0, 0, 0) + c)
        fun frame(ts: Long, key: Boolean) = FlvRemuxer.Tag(9, ts, byteArrayOf(if (key) 0x17 else 0x27, 1, 0, 0, 0, 0, 0, 0, 3, 0x65, 0x11, 0x22))
        val spsA = byteArrayOf(0x67, 1, 2, 3); val ppsA = byteArrayOf(0x68, 9)
        val spsB = byteArrayOf(0x67, 7, 7, 7, 7); val ppsB = byteArrayOf(0x68, 8, 8)
        val dir = File(System.getProperty("java.io.tmpdir"), "tikmod_cfg_${System.nanoTime()}").apply { mkdirs() }
        val flv = File(dir, "cfg.flv")
        flv.outputStream().buffered().use { out ->
            val w = FlvRemuxer.Writer(out, hasAudio = false, hasVideo = true)
            w.startSegment()
            w.write(cfgTag(avcC(spsA, ppsA)))
            for (i in 0 until 30) w.write(frame(i * 33L, i % 10 == 0))
            w.write(cfgTag(avcC(spsA, ppsA))) // identical repeat: dropped
            w.write(cfgTag(avcC(spsB, ppsB))) // real change
            w.write(frame(30 * 33L, false))   // a delta frame before the next key frame can't be decoded: skipped
            for (i in 31 until 60) w.write(frame(i * 33L, i % 10 == 0))
            assertTrue(w.configChanges == 1)
        }
        val configs = flv.inputStream().use { ins -> val r = FlvRemuxer.Reader(ins); r.readHeader(); generateSequence { r.next() }.count { it.isConfig } }
        assertTrue("both configs in the clean FLV, got $configs", configs == 2)
        val mp4 = FlvRemuxer.toMp4(flv, dir).file.readBytes()
        val inband = byteArrayOf(0, 0, 0, spsB.size.toByte()) + spsB + byteArrayOf(0, 0, 0, ppsB.size.toByte()) + ppsB + byteArrayOf(0, 0, 0, 3, 0x65)
        val found = (0..mp4.size - inband.size).any { i -> inband.indices.all { mp4[i + it] == inband[it] } }
        assertTrue("new SPS/PPS in front of the key frame", found)
        dir.deleteRecursively()
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun avcC(sps: ByteArray, pps: ByteArray) = byteArrayOf(1, 0x64, 0, 0x1f, 0xFF.toByte(), 0xE1.toByte(), 0, sps.size.toByte()) + sps +
        byteArrayOf(1, 0, pps.size.toByte()) + pps
    private fun cfgTag(c: ByteArray) = FlvRemuxer.Tag(9, 0, byteArrayOf(0x17, 0, 0, 0, 0) + c)
    private fun frame(ts: Long, key: Boolean, codecId: Int = 7) =
        FlvRemuxer.Tag(9, ts, byteArrayOf(((if (key) 0x10 else 0x20) or codecId).toByte(), 1, 0, 0, 0, 0, 0, 0, 3, 0x65, 0x11, 0x22))
    private fun contains(hay: ByteArray, needle: ByteArray) = (0..hay.size - needle.size).count { i -> needle.indices.all { hay[i + it] == needle[it] } }

    // The two SPS of a real TikTok battle recording: 640x1280 (co-host layout) and 720x1280 (alone).
    private val sps640 = hex("6764001facd940a00a1a6a0c0e0c800000030080000003e8078c18cb")
    private val sps720 = hex("6764001facd940b40a1a6a0c0e0c800000030080000003e8078c18cb")
    private val pps = hex("68ebecb22c")

    @Test
    fun pictureSizeFromSps() {
        val a = FlvRemuxer.pictureSize(FlvRemuxer.Codec.AVC, avcC(sps640, pps))
        val b = FlvRemuxer.pictureSize(FlvRemuxer.Codec.AVC, avcC(sps720, pps))
        assertTrue("640x1280, got $a", a == 640 to 1280)
        assertTrue("720x1280, got $b", b == 720 to 1280)
    }

    /**
     * A battle starts and ends: 720 -> 640 -> 720. The track is declared 720x1280 (the larger picture), and every
     * key frame coded with the 640 configuration carries its SPS/PPS, so a player that seeks there doesn't decode it
     * with the 720 ones (that was the green / striped picture).
     */
    @Test
    fun resolutionSwitchEveryKeyFrameCarriesItsConfig() {
        val dir = File(System.getProperty("java.io.tmpdir"), "tikmod_res_${System.nanoTime()}").apply { mkdirs() }
        val flv = File(dir, "res.flv")
        flv.outputStream().buffered().use { out ->
            val w = FlvRemuxer.Writer(out, hasAudio = false, hasVideo = true)
            w.startSegment()
            w.write(cfgTag(avcC(sps640, pps)))
            for (i in 0 until 40) w.write(frame(i * 33L, i % 10 == 0))       // 4 key frames at 640
            w.write(cfgTag(avcC(sps720, pps)))
            for (i in 40 until 100) w.write(frame(i * 33L, i % 10 == 0))     // 6 key frames at 720
            w.write(cfgTag(avcC(sps640, pps)))
            for (i in 100 until 130) w.write(frame(i * 33L, i % 10 == 0))    // 3 key frames at 640 again
        }
        val mp4 = FlvRemuxer.toMp4(flv, dir).file.readBytes()
        val inband640 = byteArrayOf(0, 0, 0, sps640.size.toByte()) + sps640
        val inband720 = byteArrayOf(0, 0, 0, sps720.size.toByte()) + sps720
        assertTrue("every 640 key frame carries its SPS", contains(mp4, inband640) == 7)
        assertTrue("the first 720 key frame after the switch carries its SPS", contains(mp4, inband720) == 1)
        // tkhd width/height (16.16) = 720x1280
        val tkhd = byteArrayOf(0x02, 0xD0.toByte(), 0, 0, 0x05, 0, 0, 0)
        assertTrue("track declared 720x1280", contains(mp4, tkhd) >= 1)
        dir.deleteRecursively()
    }

    /** A reconnect landed on the other codec for a while: those frames are left out, not written into the track. */
    @Test
    fun framesOfAnotherCodecAreLeftOut() {
        val dir = File(System.getProperty("java.io.tmpdir"), "tikmod_codec_${System.nanoTime()}").apply { mkdirs() }
        val flv = File(dir, "codec.flv")
        val hvcC = ByteArray(23).also { it[0] = 1; it[21] = 3 } // empty but valid enough: no arrays
        flv.outputStream().buffered().use { out ->
            val w = FlvRemuxer.Writer(out, hasAudio = false, hasVideo = true)
            w.startSegment()
            w.write(cfgTag(avcC(sps720, pps)))
            for (i in 0 until 50) w.write(frame(i * 33L, i % 10 == 0))
            w.write(FlvRemuxer.Tag(9, 0, byteArrayOf(0x1C, 0, 0, 0, 0) + hvcC))
            for (i in 50 until 60) w.write(frame(i * 33L, i % 10 == 0, codecId = 12))
            w.write(cfgTag(avcC(sps720, pps)))
            for (i in 60 until 80) w.write(frame(i * 33L, i % 10 == 0))
        }
        val res = FlvRemuxer.toMp4(flv, dir)
        val stsz = res.file.readBytes()
        assertTrue(res.hasVideo)
        // 50 + 20 H.264 frames, the 10 H.265 ones left out (sample count in stsz).
        val needle = byteArrayOf(0x73, 0x74, 0x73, 0x7A)
        val at = (0..stsz.size - 4).first { i -> needle.indices.all { stsz[i + it] == needle[it] } }
        val count = java.nio.ByteBuffer.wrap(stsz, at + 12, 4).int
        assertTrue("70 samples, got $count", count == 70)
        dir.deleteRecursively()
    }

    /** Remuxes a whole recorded FLV as the phone does at the end of a recording (env TIKMOD_REMUX; skipped otherwise). */
    @Test
    fun remuxRecordedFile() {
        val inPath = System.getenv("TIKMOD_REMUX")
        assumeTrue("TIKMOD_REMUX not set", !inPath.isNullOrBlank())
        val outDir = File(System.getenv("TIKMOD_OUT") ?: System.getProperty("java.io.tmpdir")).apply { mkdirs() }
        val t0 = System.currentTimeMillis()
        val res = FlvRemuxer.toMp4(File(inPath), outDir)
        val target = File(outDir, File(inPath).nameWithoutExtension + ".mp4"); target.delete(); res.file.renameTo(target)
        println("remux ${target.absolutePath} ${res.durationMs}ms ${target.length()} bytes in ${System.currentTimeMillis() - t0}ms")
        assertTrue(target.length() > 10_000)
    }

    /** TikTok's "origin" FLV came in AV1 (legacy id 13): the recorder must see it as unusable and move on. */
    @Test
    fun av1IsUnsupported() {
        val av1Config = FlvRemuxer.Tag(9, 0, byteArrayOf(0x1d, 0, 0, 0, 0, 0x81.toByte(), 0x08, 0x0c, 0))
        val av1Frame = FlvRemuxer.Tag(9, 40, byteArrayOf(0x2d, 1, 0, 0, 0, 0x12, 0))
        val enhancedAv1 = FlvRemuxer.Tag(9, 0, byteArrayOf(0x90.toByte(), 'a'.code.toByte(), 'v'.code.toByte(), '0'.code.toByte(), '1'.code.toByte(), 0x81.toByte()))
        val avc = FlvRemuxer.Tag(9, 0, byteArrayOf(0x17, 1, 0, 0, 0, 0, 0, 0, 3, 0x65, 0x11, 0x22))
        val hevc = FlvRemuxer.Tag(9, 0, byteArrayOf(0x1C, 1, 0, 0, 0, 0, 0, 0, 3, 0x26, 0x01, 0x22))
        val audio = FlvRemuxer.Tag(8, 0, byteArrayOf(0xAF.toByte(), 1, 0x21, 0x10, 0x04))
        assertTrue(FlvRemuxer.unsupportedVideo(av1Config))
        assertTrue(FlvRemuxer.unsupportedVideo(av1Frame))
        assertTrue(FlvRemuxer.unsupportedVideo(enhancedAv1))
        assertTrue(!FlvRemuxer.unsupportedVideo(avc))
        assertTrue(!FlvRemuxer.unsupportedVideo(hevc))
        assertTrue(!FlvRemuxer.unsupportedVideo(audio))
    }
}

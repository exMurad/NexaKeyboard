package com.murad.nexakeyboard

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * v2.6.0 — Gemini-অডিও ভয়েস টাইপিংয়ের রেকর্ডার।
 *
 * Smart Voice Writer-এর পদ্ধতি, নিজে বানানো (ওদের কোড নয়): মাইক
 * থেকে 16 kHz mono PCM রেকর্ড করে WAV ফাইলে লেখে; থামলে Gemini-কে
 * পাঠানোর জন্য File ফেরত দেয়। Gemini ডকে WAV তালিকাভুক্ত, আর
 * 16 kHz-ই Gemini অডিও বোঝার হার — তাই এই ফরম্যাট।
 *
 * অডিও ফোনে রাখা হয় না — ট্রান্সক্রাইবের জন্য bytes পড়ার পর
 * temp ফাইল মুছে ফেলা হয় (SVW ৪৮ ঘণ্টা রাখে, আমরা রাখি না)।
 * সর্বোচ্চ ৪ মিনিট (inline 20 MB সীমার ভেতরে থাকে: ৪ মিনিট
 * ≈ ৭.৭ MB PCM → base64-এ ~১০.৩ MB) — সীমা পেরোলে রেকর্ড
 * নিজেই থামে আর onMaxDuration ডাকে, যাতে সার্ভিস থামার
 * ফ্লো চালাতে পারে।
 */
class GeminiAudioRecorder(
    private val cacheDir: File,
    private val onMaxDuration: () -> Unit
) {
    companion object {
        const val SAMPLE_RATE = 16000
        const val MAX_SECONDS = 240
        private const val MAX_BYTES = SAMPLE_RATE * 2 * MAX_SECONDS
        // v2.7.41 (5) — চাংক-কাটের সীমা: থামা (নীরবতা) ৮০০ms,
        // এক চাংকে সর্বোচ্চ ৮ সেকেন্ড, চাংক হতে অন্তত ২ সেকেন্ড
        // কথা লাগে; ছোট নীরবতা (শব্দের ফাঁক) ১০০ms।
        const val CHUNK_PAUSE_MS = 800L
        const val CHUNK_MAX_MS = 8000L
        const val CHUNK_MIN_SPEECH_MS = 2000L
        const val CHUNK_QUIET_MS = 100L
        // wavSpeechLike-এর মতোই: ১৬-বিট স্যাম্পলের RMS ২০০-এর
        // নিচে মানে নীরবতা।
        const val CHUNK_SPEECH_RMS = 200.0

        /** PCM bytes → WAV bytes (৪৪-বাইট হেডার + PCM) — চাংক/
         *  টেইল পাঠানোর জন্য, ফাইল না লিখেই। */
        fun pcmToWavBytes(pcm: ByteArray): ByteArray {
            val header = ByteArray(44)
            fun putStr(off: Int, s: String) {
                s.toByteArray(Charsets.US_ASCII).copyInto(header, off)
            }
            fun putInt(off: Int, v: Int) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v shr 8) and 0xFF).toByte()
                header[off + 2] = ((v shr 16) and 0xFF).toByte()
                header[off + 3] = ((v shr 24) and 0xFF).toByte()
            }
            fun putShort(off: Int, v: Int) {
                header[off] = (v and 0xFF).toByte()
                header[off + 1] = ((v shr 8) and 0xFF).toByte()
            }
            putStr(0, "RIFF")
            putInt(4, 36 + pcm.size)
            putStr(8, "WAVE")
            putStr(12, "fmt ")
            putInt(16, 16)
            putShort(20, 1) // PCM
            putShort(22, 1) // mono
            putInt(24, SAMPLE_RATE)
            putInt(28, SAMPLE_RATE * 2)
            putShort(32, 2) // block align
            putShort(34, 16) // bits per sample
            putStr(36, "data")
            putInt(40, pcm.size)
            return header + pcm
        }
    }

    private var recorder: AudioRecord? = null
    private var recordThread: Thread? = null
    @Volatile
    private var recording = false
    private val pcmOut = ByteArrayOutputStream()
    private var finalized = false

    /** v2.7.41 (5) — চাংক-কাটের কলব্যাক: রেকর্ড-থ্রেড থেকে
     *  ডাকা হয়, প্যারামিটার = কাট-পয়েন্ট পর্যন্ত PCM বাইট
     *  (এই পর্যন্ত অডিও একটা চাংক হিসেবে পাঠানো যায়)।
     *  সার্ভিস এটা ধরে Gemini-কে চাংক পাঠায়। */
    var onChunkCut: ((Int) -> Unit)? = null

    /** রেকর্ড চলতে থাকা অবস্থায় এখন পর্যন্ত জমা PCM-এর কপি
     *  (চাংক-স্ট্রিমিংয়ের জন্য — থামার অপেক্ষা না করে)। */
    fun snapshotPcm(): ByteArray {
        synchronized(pcmOut) { return pcmOut.toByteArray() }
    }

    /** রেকর্ড শুরু — সফল হলে true, শুরু করা না গেলে false। */
    fun start(): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val bufferSize = maxOf(minBuf, 8192)
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        } catch (e: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        recorder = rec
        recording = true
        val mainHandler = Handler(Looper.getMainLooper())
        recordThread = Thread {
            val buf = ShortArray(1024)
            try {
                rec.startRecording()
            } catch (e: Exception) {
                recording = false
                return@Thread
            }
            // v2.7.41 (5) — চাংক-কাটের অবস্থা: বর্তমান চাংক
            // কোথা থেকে শুরু, এতে কথা শোনা গেছে কি না, চলতি
            // নীরবতা কখন শুরু, শেষ ছোট-নীরবতা (শব্দের ফাঁক)
            // কোথা থেকে শুরু। এক বাফার = ১০২৪ স্যাম্পল = ৬৪ms।
            var chunkStartBytes = 0
            var speechSeenInChunk = false
            var silenceStartBytes: Int? = null
            var silenceBuffers = 0
            var lastQuietBytes: Int? = null
            var cutPending: Int? = null
            while (recording) {
                val read = try {
                    rec.read(buf, 0, buf.size)
                } catch (e: Exception) {
                    break
                }
                if (read <= 0) continue
                // এই বাফারের RMS (নীরবতা না কথা)।
                var sumSq = 0.0
                for (i in 0 until read) {
                    val v = buf[i].toDouble()
                    sumSq += v * v
                }
                val rms = kotlin.math.sqrt(sumSq / read)
                synchronized(pcmOut) {
                    // Short -> little-endian 16-bit PCM bytes।
                    for (i in 0 until read) {
                        val s = buf[i].toInt()
                        pcmOut.write(s and 0xFF)
                        pcmOut.write((s shr 8) and 0xFF)
                    }
                    val pcmNow = pcmOut.size()
                    val bufBytes = read * 2
                    if (rms >= CHUNK_SPEECH_RMS) {
                        speechSeenInChunk = true
                        silenceBuffers = 0
                        silenceStartBytes = null
                    } else {
                        if (silenceStartBytes == null) silenceStartBytes = pcmNow - bufBytes
                        silenceBuffers++
                        // ১০০ms+ নীরবতা = শব্দের ফাঁক — লম্বা
                        // চাংক কাটার সময় এখানেই কাটা নিরাপদ।
                        if (silenceBuffers * 64L >= CHUNK_QUIET_MS) {
                            lastQuietBytes = silenceStartBytes
                        }
                        // থামা-কাট: কথা + ৮০০ms নীরবতা, চাংকে
                        // অন্তত ২ সেকেন্ড কথা থাকলে — নীরবতার
                        // শুরুতে কাটো (নীরবতা পরের চাংকে যায়)।
                        val silenceStart = silenceStartBytes
                        if (speechSeenInChunk && silenceStart != null &&
                            silenceBuffers * 64L >= CHUNK_PAUSE_MS &&
                            silenceStart - chunkStartBytes >= CHUNK_MIN_SPEECH_MS * SAMPLE_RATE * 2 / 1000
                        ) {
                            cutPending = silenceStart
                        }
                    }
                    // লম্বা-কাট: চাংক ৮ সেকেন্ড পেরিয়ে গেলে
                    // শেষ শব্দের ফাঁকে কাটো, ফাঁক না থাকলে
                    // এখানেই — নইলে টেইল লম্বা হয়ে লেটেন্সি
                    // কমবে না।
                    if (cutPending == null && speechSeenInChunk &&
                        pcmNow - chunkStartBytes >= CHUNK_MAX_MS * SAMPLE_RATE * 2 / 1000
                    ) {
                        val quiet = lastQuietBytes
                        cutPending = if (quiet != null && quiet - chunkStartBytes >= CHUNK_MIN_SPEECH_MS * SAMPLE_RATE * 2 / 1000) quiet else pcmNow
                    }
                    if (cutPending != null) {
                        chunkStartBytes = cutPending!!
                        speechSeenInChunk = false
                        silenceBuffers = 0
                        silenceStartBytes = null
                        lastQuietBytes = null
                    }
                    if (pcmOut.size() >= MAX_BYTES) {
                        // সীমা পেরিয়েছে — রেকর্ড থামাও, সার্ভিসকে
                        // জানাও যাতে থামার ফ্লো চলে (ট্রান্সক্রাইব)।
                        recording = false
                        mainHandler.post { onMaxDuration() }
                    }
                }
                // লক ছেড়ে কলব্যাক ডাকো (snapshotPcm-এর সাথে
                // ডেডলক ঠেকাতে — কলব্যাকের ভেতরে snapshot নেওয়া হয়)।
                cutPending?.let { cut ->
                    cutPending = null
                    try { onChunkCut?.invoke(cut) } catch (e: Exception) { }
                }
            }
            try {
                rec.stop()
            } catch (e: Exception) {
            }
            rec.release()
        }.also { it.start() }
        return true
    }

    /**
     * রেকর্ড থামিয়ে WAV ফাইল ফেরত দেয় (cacheDir-এ temp ফাইল)।
     * কিছু রেকর্ড না হলে null। একবারই finalize হয় — দ্বিতীয়বার
     * ডাকলে একই ফাইল ফেরত দেয়।
     */
    fun stop(): File? {
        if (finalized) return lastFile
        finalized = true
        recording = false
        try {
            recordThread?.join(2000)
        } catch (e: Exception) {
        }
        recordThread = null
        recorder = null
        val pcm: ByteArray
        synchronized(pcmOut) {
            pcm = pcmOut.toByteArray()
        }
        if (pcm.isEmpty()) return null
        val file = File(cacheDir, "gemini-voice-take.wav")
        return try {
            writeWav(file, pcm)
            lastFile = file
            file
        } catch (e: Exception) {
            null
        }
    }

    private var lastFile: File? = null

    /** 44-byte PCM WAV হেডার + ডেটা লেখা (16 kHz, mono, 16-bit)। */
    private fun writeWav(file: File, pcm: ByteArray) {
        FileOutputStream(file).use { out ->
            out.write(pcmToWavBytes(pcm))
        }
    }
}

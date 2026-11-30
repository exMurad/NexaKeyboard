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
    }

    private var recorder: AudioRecord? = null
    private var recordThread: Thread? = null
    @Volatile
    private var recording = false
    private val pcmOut = ByteArrayOutputStream()
    private var finalized = false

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
            while (recording) {
                val read = try {
                    rec.read(buf, 0, buf.size)
                } catch (e: Exception) {
                    break
                }
                if (read <= 0) continue
                synchronized(pcmOut) {
                    // Short -> little-endian 16-bit PCM bytes।
                    for (i in 0 until read) {
                        val s = buf[i].toInt()
                        pcmOut.write(s and 0xFF)
                        pcmOut.write((s shr 8) and 0xFF)
                    }
                    if (pcmOut.size() >= MAX_BYTES) {
                        // সীমা পেরিয়েছে — রেকর্ড থামাও, সার্ভিসকে
                        // জানাও যাতে থামার ফ্লো চলে (ট্রান্সক্রাইব)।
                        recording = false
                        mainHandler.post { onMaxDuration() }
                    }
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
        val byteRate = SAMPLE_RATE * 2
        val dataSize = pcm.size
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
        putInt(4, 36 + dataSize)
        putStr(8, "WAVE")
        putStr(12, "fmt ")
        putInt(16, 16)
        putShort(20, 1) // PCM
        putShort(22, 1) // mono
        putInt(24, SAMPLE_RATE)
        putInt(28, byteRate)
        putShort(32, 2) // block align
        putShort(34, 16) // bits per sample
        putStr(36, "data")
        putInt(40, dataSize)
        FileOutputStream(file).use { out ->
            out.write(header)
            out.write(pcm)
        }
    }
}

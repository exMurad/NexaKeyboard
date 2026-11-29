package com.murad.nexakeyboard

import android.content.Context
import android.content.Intent
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v2.5.4-diag — ক্র্যাশ ধরার হ্যান্ডলার।
 *
 * অ্যাপের কোথাও ধরা না পড়া (uncaught) exception হলে সেটা
 * চুপচাপ বন্ধ হয়ে যাওয়ার বদলে CrashActivity খুলে কারণটা
 * স্ক্রিনে দেখায়, যাতে মুরাদ স্ক্রিনশট পাঠালেই আসল কারণ
 * (exception-এর নাম, মেসেজ, stack trace) ধরা পড়ে।
 *
 * সাবধান: CrashHandler / CrashActivity কোথাও R ক্লাস ছোঁয় না
 * (লেআউট কোডে বানানো হয়), তাই R ক্লাস না থাকলেও এই
 * হ্যান্ডলার কাজ করবে।
 */
object CrashHandler {

    /** একবারই হ্যান্ডলার বসবে; ক্র্যাশ ধরতে গিয়ে আবার ক্র্যাশ
     *  হলে যাতে লুপ না হয়, সেজন্য দ্বিতীয়বার এলে আর কিছু করা
     *  হবে না। */
    private val handling = AtomicBoolean(false)

    fun install(context: Context) {
        val appContext = context.applicationContext
        Thread.setDefaultUncaughtExceptionHandler { _, throwable ->
            if (!handling.compareAndSet(false, true)) {
                // ইতিমধ্যে একটা ক্র্যাশ ধরা হচ্ছে — লুপ এড়াতে
                // আর কিছু না করে প্রসেস মেরে ফেলো।
                android.os.Process.killProcess(android.os.Process.myPid())
                return@setDefaultUncaughtExceptionHandler
            }
            try {
                val info = buildCrashInfo(throwable)
                val intent = Intent(appContext, CrashActivity::class.java).apply {
                    putExtra("crash_info", info)
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TASK
                    )
                }
                appContext.startActivity(intent)
            } catch (e: Exception) {
                // হ্যান্ডলার নিজে যাতে কখনো ক্র্যাশ না করে।
            }
            android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    /** Exception-এর নাম + মেসেজ + stack trace-এর প্রথম
     *  ~৩০ লাইন — স্ক্রিনে দেখানোর মতো ছোট রাখা। */
    private fun buildCrashInfo(throwable: Throwable): String {
        val sw = StringWriter()
        val pw = PrintWriter(sw)
        try {
            throwable.printStackTrace(pw)
        } catch (e: Exception) {
            // printStackTrace ব্যর্থ হলেও নাম-মেসেজটুকু থাকবে।
        }
        pw.flush()
        val full = sw.toString()
        val lines = full.lines()
        val head = throwable.toString()
        val trace = lines.drop(1).take(30).joinToString("\n")
        return if (trace.isBlank()) head else "$head\n$trace"
    }
}

package com.murad.nexakeyboard

import android.app.Application

/**
 * v2.5.4-diag — অ্যাপ চালু হওয়ার প্রথম মুহূর্তেই ক্র্যাশ
 * হ্যান্ডলার বসানো হয়। MainActivity.onCreate-এও বসানো হয়,
 * কিন্তু অ্যাক্টিভিটির ক্লাস লোড হওয়ার সময়েই (যেমন R বা
 * AppCompat ক্লাস না থাকলে) ক্র্যাশ হলে onCreate পর্যন্ত
 * পৌঁছানোই যায় না — Application.onCreate অ্যাক্টিভিটি
 * তৈরির আগেই চলে, তাই এখানে বসানো হ্যান্ডলার ওই
 * ক্র্যাশগুলোও ধরে CrashActivity দেখাতে পারবে।
 */
class NexaApplication : Application() {
    override fun onCreate() {
        CrashHandler.install(this)
        super.onCreate()
    }
}

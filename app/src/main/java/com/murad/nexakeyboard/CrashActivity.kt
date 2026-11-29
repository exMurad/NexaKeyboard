package com.murad.nexakeyboard

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * v2.5.4-diag — ক্র্যাশ রিপোর্ট দেখানোর স্ক্রিন।
 *
 * সাধারণ android.app.Activity (AppCompat নয়), লেআউট
 * কোডে বানানো — R ক্লাস বা AppCompat থিম ছোঁয় না, তাই
 * অ্যাপের আসল ক্র্যাশ যে কারণেই হোক, এই স্ক্রিনটা
 * খুলবে। উপরে বাংলায় লেখা থাকে কী করতে হবে, নিচে
 * ক্র্যাশের আসল তথ্য (exception + stack trace)।
 */
class CrashActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val info = intent.getStringExtra("crash_info")
            ?: "ক্র্যাশের তথ্য পাওয়া যায়নি।"

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(32, 48, 32, 48)
        }

        val title = TextView(this).apply {
            text = "অ্যাপটা বন্ধ হয়ে গেছে — এই স্ক্রিনের ছবি তুলে সাকিনকে পাঠান"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#D93025"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        root.addView(title)

        val hint = TextView(this).apply {
            text = "নিচে বন্ধ হওয়ার আসল কারণ লেখা আছে — এটার ছবি পাঠালেই সাকিন বুঝতে পারবে কী ঠিক করতে হবে।"
            textSize = 16f
            setTextColor(Color.parseColor("#202124"))
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        root.addView(hint)

        val crashText = TextView(this).apply {
            text = info
            textSize = 13f
            setTextColor(Color.parseColor("#202124"))
            setTextIsSelectable(true)
        }

        val scroll = ScrollView(this).apply {
            addView(crashText)
        }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT
            )
        )

        setContentView(root)
    }
}

package com.shomer.phone.activities

import android.content.Intent
import com.shomer.phone.helpers.PhoneTaskScreens
import org.fossify.commons.activities.BaseSplashActivity

class SplashActivity : BaseSplashActivity() {
    override fun initActivity() {
        startActivity(Intent(this, MainActivity::class.java).apply {
            // First launch uses the original normal start. Reorder only a verified live history window in this task.
            if (PhoneTaskScreens.hasLiveMainInTask(this@SplashActivity)) addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
        finish()
    }
}

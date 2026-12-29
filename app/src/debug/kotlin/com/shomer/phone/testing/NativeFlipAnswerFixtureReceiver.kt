package com.shomer.phone.testing

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.telecom.TelecomManager
import com.shomer.phone.helpers.NativeFlipOpenAnswer

/** Disposable emulator only. Real Settings.Global with an injected reference identity, never a live call. */
class NativeFlipAnswerFixtureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            check(context.packageName.endsWith(".debug") && Build.VERSION.SDK_INT == 30 &&
                (Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" || Build.FINGERPRINT.contains("generic")))
            check(context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == context.packageName)
            fun value() = Settings.Global.getInt(context.contentResolver, NativeFlipOpenAnswer.KEY, 1)
            fun sync(on: Boolean) = NativeFlipOpenAnswer.syncForDevice(context, on, "TCL", "T408DL", "Gflip6_TF")
            check(value() == 1)
            if (intent.getBooleanExtra("denied", false)) {
                check(sync(false) == NativeFlipOpenAnswer.Result.FAILED && value() == 1)
                resultData = "PASS denied native write preserves system setting"
            } else {
                check(NativeFlipOpenAnswer.syncForDevice(context, false, "Google", "Pixel 2", "walleye") == NativeFlipOpenAnswer.Result.NOT_APPLICABLE && value() == 1)
                check(sync(false) == NativeFlipOpenAnswer.Result.UPDATED && value() == 0)
                check(sync(false) == NativeFlipOpenAnswer.Result.MATCHED && value() == 0)
                check(sync(true) == NativeFlipOpenAnswer.Result.UPDATED && value() == 1)
                resultData = "PASS real Global off on and unrelated device untouched"
            }
            resultCode = 1
        } catch (e: Throwable) {
            resultCode = 0
            resultData = "FAILED: ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}

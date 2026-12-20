package com.shomer.phone.activities

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import org.fossify.commons.activities.BaseSimpleActivity
import org.fossify.commons.extensions.showErrorToast
import org.fossify.commons.helpers.isQPlus
import com.shomer.phone.R
import com.shomer.phone.dpad.OkHold
import com.shomer.phone.extensions.openSettingsSafely
import com.shomer.phone.helpers.SoftKeys
import com.shomer.phone.helpers.VoicemailPlayer

open class SimpleActivity : BaseSimpleActivity() {
    internal val voicemailPlayer by lazy(LazyThreadSafetyMode.NONE) { VoicemailPlayer() }
    /** False for a screen whose left softkey is not Menu (the call screen); it then handles SOFT_LEFT itself. */
    protected open val leftSoftkeyIsMenu = true

    /**
     * True for a screen where OK clicks on release and a held OK runs the focused row's long-click once. The call
     * screen and the dialer give OK their own meaning and keep it false.
     */
    protected open val okClicksOnRelease = false
    private val okHold = OkHold()
    protected open fun focusedActionIdentity(view: View?): Any? = null
    protected fun cancelOkGesture() = okHold.reset()

    override fun onPause() {
        cancelOkGesture()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) cancelOkGesture()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (okClicksOnRelease && okHold.handle(event, currentFocus, focusedActionIdentity(currentFocus))) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (okClicksOnRelease) {
            window.decorView.viewTreeObserver.addOnGlobalFocusChangeListener { old, new ->
                if (old !== new) cancelOkGesture()
            }
        }
        if (leftSoftkeyIsMenu) {
            SoftKeys.leftKeyOpensMenu(this)
        }
    }

    override fun getAppIconIDs() = arrayListOf(
        R.mipmap.ic_launcher_red,
        R.mipmap.ic_launcher_pink,
        R.mipmap.ic_launcher_purple,
        R.mipmap.ic_launcher_deep_purple,
        R.mipmap.ic_launcher_indigo,
        R.mipmap.ic_launcher_blue,
        R.mipmap.ic_launcher_light_blue,
        R.mipmap.ic_launcher_cyan,
        R.mipmap.ic_launcher_teal,
        R.mipmap.ic_launcher,
        R.mipmap.ic_launcher_light_green,
        R.mipmap.ic_launcher_lime,
        R.mipmap.ic_launcher_yellow,
        R.mipmap.ic_launcher_amber,
        R.mipmap.ic_launcher_orange,
        R.mipmap.ic_launcher_deep_orange,
        R.mipmap.ic_launcher_brown,
        R.mipmap.ic_launcher_blue_grey,
        R.mipmap.ic_launcher_grey_black
    )

    override fun getAppLauncherName() = getString(R.string.app_launcher_name)

    override fun getRepositoryName() = "Phone"

    /**
     * Commons starts Android's "default phone app" screen without a guard on Android 10+. Some trimmed systems
     * (DumberOS and other keypad-phone builds among them) leave that screen out, and the app crashed on its very
     * first start. Returns false when no such screen was opened, so the caller can go on without the role.
     */
    fun askToBeDefaultDialer(): Boolean {
        // Commons does nothing when the role is not offered at all, and then no answer ever comes back
        if (isQPlus() && getSystemService(RoleManager::class.java)?.isRoleAvailable(RoleManager.ROLE_DIALER) != true) {
            return false
        }

        return try {
            launchSetDefaultDialerIntent()
            true
        } catch (e: ActivityNotFoundException) {
            openSettingsSafely { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
            false
        } catch (e: SecurityException) {
            showErrorToast(e)
            false
        }
    }

    /** The same guard for the caller-ID (call blocking) role. */
    fun askToBeCallerIdApp() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            setDefaultCallerIdApp()
        } catch (e: ActivityNotFoundException) {
            openSettingsSafely { startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) }
        } catch (e: SecurityException) {
            showErrorToast(e)
        }
    }
}

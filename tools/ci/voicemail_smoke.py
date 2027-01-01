"""Android 11 fixture: system notification rows with synthetic SIM identities; never call voicemail."""
import subprocess
import time

PKG = "com.shomer.phone.debug"
FIXTURE = PKG + "/com.shomer.phone.testing.CarrierVoicemailFixtureReceiver"
for test in ("reset", "vvm_reason_categories", "mailbox_native_identity", "vvm_sources", "vvm_mwi", "vvm_remove", "vvm_isolation", "vvm_cleared", "vvm_compat_single", "vvm_compat_duplicate", "vvm_compat_reject", "vvm_compat_clear",
             "vvm_compat_multi", "vvm_compat_multi_retain", "vvm_compat_mwi", "vvm_compat_mwi_retained",
             "vvm_restore_dismiss_setup", "vvm_restore_dismiss", "vvm_restore_dismissed", "vvm_enrolled_signal", "vvm_enrolled_retains", "vvm_enrolled_clears", "vvm_enrolled_isolated", "post", "assert_post", "stale", "dismiss", "refresh",
             "assert_refresh", "persistent", "overflow", "assert_overflow", "clear"):
    output = subprocess.check_output(("adb", "shell", "am", "broadcast", "-n", FIXTURE,
                                      "--es", "scenario", test), timeout=30, text=True)
    assert "result=1" in output and f"PASS {test} carrier voicemail fixture" in output, output
    print(f"PASS: {test}", flush=True)
    time.sleep(1)

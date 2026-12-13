# TCL 4058G cover display: evidence and ship decision

**Phone does not currently draw caller details on a secondary display.** We did not find a trusted, exact physical
cover identity for an unmodified 4058G Android 11 build. This does not establish that Android never exposes that
panel, and it does not change the stock system UI's own behavior. Phone still uses the main call screen and
notifications. Overlay permission, a model string, display dimensions, a presentation flag, or merely being the
second display are not evidence that a display is the built-in cover.

## What the sources establish

| Source | What it establishes, and what it does not |
| --- | --- |
| [4058G firmware inventory](https://github.com/jameswagar/TCL-Flip-2-Advanced-Settings/blob/main/FIRMWARE_VISIBILITY.md) | Its author recorded an unbranded 4058G Android 11 on `TCL/4058G/Gflip6_NA_OM:11/RP1A.200720.011/UPEJ:user/release-keys`. This identifies the reported build, not the physical cover panel or its app-visible identity. |
| [Owner archive for 4058G UPCI](https://github.com/Shomer-TCL/shomer-images/tree/6d009565bc8ad6cd0bbc07110198ae623c9bdf10/stock/UPCI) | The archive inventory contains recovery and verification metadata, not the UPCI system/vendor display stack or a runtime display capture. Its recorded boot-verification state is not a pristine boot attestation. |
| [Image archive's KEKA provenance](https://github.com/Shomer-TCL/shomer-images/blob/838033a64f72a84dc363ce9221521813fccdc502/README.md) and [JoySystemUI inventory](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/README.md) | The JoySystemUI decompile is sourced from KEKA. The source image archive identifies that image as **T408DL**, despite the decompile repository's top-level family label mentioning 4058G. Its small-screen implementation is not proof for UPCI/UPEJ 4058G, and neither 4058W nor 4058L is a substitute. |
| [Shomer ROM variant plan](https://github.com/Shomer-TCL/shomer-rom/blob/main/variants/v3-strip/flash-plan.json#L1-L14) | The UPCI/4058G and KEKA/T408DL installation routes have separate recovery/verification files, but the plan uses the same modified system image for both. That plan and its build variants contain no stock 4058G physical-display mapping. Running the shared Shomer system image on 4058G would not verify the original stock display stack. |
| [AARE CarDisplay implementation](https://github.com/Shomer-TCL/AARE/blob/ecd81d8b5efeeff1321364600dd27d972d46ff36/app/src/main/java/net/prototux/aare/video/CarDisplay.kt#L58-L97) | AARE owns a separate virtual display named `AARE car` and retains the ID returned by its creation call. It can have presentation and trusted flags and launches its car UI on that session display. It is not the phone's cover panel; private AARE source was read only. |

## How the archived KEKA SystemUI draws the cover

In the decompile, [`StatusBar.makeStatusBarView()`](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/sources/com/android/systemui/statusbar/phone/StatusBar.java#L1093-L1106)
calls `setSmallScreen(context)`. [`setSmallScreen()` and `SubDisplay`](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/sources/com/android/systemui/statusbar/phone/StatusBar.java#L4225-L4269)
inflate the stock small-screen view and open a `Presentation` on the **last display returned by
`DisplayManager.getDisplays()`** when the list has more than one entry. There is no check of hardware
type, address, name or ID. [The lid handler](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/sources/com/android/systemui/statusbar/phone/StatusBar.java#L4210-L4223)
re-shows that stored presentation on closure; [its UI handler](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/sources/com/android/systemui/statusbar/phone/StatusBar.java#L2043-L2059)
updates the small-screen view's visibility/state. The generic [`KeyguardDisplayManager`](https://github.com/Shomer-TCL/modded-tcl-apps/blob/3563f55d854efc14b17c62fdc6957234d691c620/joysystemui/sources/com/android/keyguard/KeyguardDisplayManager.java#L99-L138)
is a separate path; it excludes the default/private displays for a general lockscreen presentation.

This is evidence of how the archived **KEKA** APK routes its UI, not proof that its chosen display is always a cover
panel, or evidence for the UPCI/UPEJ 4058G. Do not reproduce the stock enumeration heuristic.

AARE should keep using the display object from its own session, never discover its car surface by choosing an
arbitrary secondary logical display. Phone must not reuse AARE's ID or identify its hardware cover by ruling out
the name `AARE car`. Android logical display IDs are handles for a running display topology, not stable hardware
identities. **No AARE code or ROM setting was changed.**

## Evidence required before enabling Phone's renderer

1. Obtain an exact-model existing read-only capture from an **unmodified TCL 4058G** with software/build
   fingerprint, Android version and stock display stack provenance. UPCI and UPEJ must each be verified if both
   are supported. A verified stock image can corroborate framework classification, but is not on its own a live
   cover-assignment test.
2. Obtain matching DisplayManager and SurfaceFlinger display inventories with the lid open and closed. Pair names,
   physical type/address or stable hardware key, system ownership, full display flags, geometry and power state
   with which physical screen changed. Save only display/build metadata; don't attach account data, phone numbers,
   device serials or partition dumps containing per-unit radio data.
3. Require a trustworthy identity observable by the actual APK on that firmware, or documented platform-provided
   evidence through an authenticated Shomer ROM interface. A value only visible in a debug dump is not sufficient
   for runtime selection. Do not use a hidden-API workaround.
4. On a spare phone, verify that the selected panel is actually the lid cover and repeat after reboot, display
   removal and reconnect, with an unrelated presentation/virtual display present in either enumeration order.
   Confirm there is no caller detail when proof is unavailable, stale, or ambiguous. Use synthetic caller text;
   no emergency calls are needed.

### Phone-side setting and device acceptance

The Phone option **Allow caller ID on a supported cover screen** controls only the private ringing signal. Changing it refreshes an active ringing notification and does not grant overlay permission or enable a direct secondary-display renderer. A ROM consumer and a verified physical cover display are still required. On hardware, test both settings while ringing, locked-screen privacy, notification retirement on answer/cancel, and no caller details on AARE or other secondary displays.

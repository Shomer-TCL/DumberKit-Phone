package com.android.incallui

import com.shomer.phone.services.CallService

/**
 * The in-call service under the class name the phone's stock Telecom binds for the system dialer
 * (its incall_default_class is com.android.incallui.InCallServiceImpl). When the ROM makes this app the system
 * dialer (config_defaultDialer), Telecom binds exactly <dialer package>/<that class>; any other class name is
 * never bound, so no call screen, call notification or cover display would show. Elsewhere (not the system
 * dialer) Android binds it as an ordinary default dialer's in-call service.
 */
class InCallServiceImpl : CallService()

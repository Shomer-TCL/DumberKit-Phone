package com.shomer.phone.helpers

import org.fossify.commons.helpers.TAB_CALL_HISTORY
import org.fossify.commons.helpers.TAB_CONTACTS
import org.fossify.commons.helpers.TAB_FAVORITES

// shared prefs
const val SPEED_DIAL = "speed_dial"
const val REMEMBER_SIM_PREFIX = "remember_sim_"
const val DEFAULT_CALL_SIM = "default_call_sim"
const val DEFAULT_CALL_SIM_ASK = "default_call_sim_ask"
val SLEEP_TIMER_MINUTES = listOf(5, 10, 15, 30, 45, 60, 90, 120)
const val ASSISTED_DIALING = "assisted_dialing"
const val ANSWER_WITH = "answer_with"
const val ANSWER_WITH_TALK = 0
const val ANSWER_WITH_ANY_KEY = 1
const val FLIP_OPEN_ANSWER = "flip_open_answer"
const val FLIP_CLOSE_END = "flip_close_end"
const val FLIP_CLOSE_END_OFF = 0
const val FLIP_CLOSE_END_ALWAYS = 1
const val FLIP_CLOSE_END_NOT_SPEAKER = 2
const val FLIP_SENSOR_OPEN_VALUE = "flip_sensor_open_value"
const val FLIP_SENSOR_NAME = "flip_sensor_name"
const val OUTER_SCREEN_CALLER = "outer_screen_caller"
const val SHOW_RECORD_BUTTON = "show_record_button"
const val RECORD_EVERY_CALL = "record_every_call"
const val RECORDING_SOURCE = "recording_source"
const val MIN_SPEED_DIAL_CODE = 2 // 1 is always the voicemail
const val MAX_SPEED_DIAL_CODE = 99
const val NUMBER_NOTE_PREFIX = "number_note_"
const val GROUP_SUBSEQUENT_CALLS = "group_subsequent_calls"
const val OPEN_DIAL_PAD_AT_LAUNCH = "open_dial_pad_at_launch"
const val DISABLE_PROXIMITY_SENSOR = "disable_proximity_sensor"
const val DISABLE_SWIPE_TO_ANSWER = "disable_swipe_to_answer"
const val SHOW_TABS = "show_tabs"
const val FAVORITES_CONTACTS_ORDER = "favorites_contacts_order"
const val FAVORITES_CUSTOM_ORDER_SELECTED = "favorites_custom_order_selected"
const val WAS_OVERLAY_SNACKBAR_CONFIRMED = "was_overlay_snackbar_confirmed"
const val DIALPAD_VIBRATION = "dialpad_vibration"
const val DIALPAD_BEEPS = "dialpad_beeps"
const val HIDE_DIALPAD_NUMBERS = "hide_dialpad_numbers"
const val ALWAYS_SHOW_FULLSCREEN = "always_show_fullscreen"

const val ALL_TABS_MASK = TAB_CONTACTS or TAB_FAVORITES or TAB_CALL_HISTORY

// DumberKit: the call history comes first, the app starts on it
val tabsList = arrayListOf(TAB_CALL_HISTORY, TAB_CONTACTS, TAB_FAVORITES)

/** The tabs shown, in their order, from the "Manage shown tabs" setting. */
fun visibleTabs(showTabs: Int) = tabsList.filter { showTabs and it != 0 }

private const val PATH = "com.shomer.phone.action."
const val ACCEPT_CALL = PATH + "ACCEPT_CALL"
const val DECLINE_CALL = PATH + "DECLINE_CALL"

const val DIALPAD_TONE_LENGTH_MS = 150L // The length of DTMF tones in milliseconds

// DumberKit
const val DPAD_TOUCH_ENABLED = "dpad_touch_enabled"
const val DPAD_SCREEN_OFF_ASKED = "dpad_screen_off_asked"

// ported features
const val MISSED_CALL_ACTION_CALL_BACK = PATH + "MISSED_CALL_BACK"
const val MISSED_CALL_ACTION_MESSAGE = PATH + "MISSED_CALL_MESSAGE"
const val MISSED_CALL_ACTION_OPEN = PATH + "MISSED_CALL_OPEN"
const val MISSED_CALL_ACTION_DISMISS = PATH + "MISSED_CALL_DISMISS"
const val EXTRA_MISSED_NUMBER = "missed_number"
const val EXTRA_SHOW_MISSED_CALLS = "show_missed_calls"

/** MainActivity opens on the call history tab, with any open search closed (the green Call key, CallButtonActivity). */
const val EXTRA_OPEN_CALL_HISTORY = "open_call_history"
const val CALL_LOG_FILTER = "call_log_filter"
const val QUICK_REPLIES = "quick_replies"
const val CALL_FILTER_ALL = 0
const val CALL_FILTER_MISSED = 1
const val CALL_FILTER_INCOMING = 2
const val CALL_FILTER_OUTGOING = 3
const val CALL_FILTER_CONTACTS = 4

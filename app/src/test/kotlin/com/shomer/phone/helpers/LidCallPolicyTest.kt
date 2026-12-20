package com.shomer.phone.helpers

import com.shomer.phone.helpers.LidCallPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Test

class LidCallPolicyTest {
    private fun action(open: Boolean, confirmed: Boolean = true, ringing: Boolean = false,
                       inCall: Boolean = true, openToAnswer: Boolean = true,
                       mode: Int = FLIP_CLOSE_END_ALWAYS, speaker: Boolean = false) =
        LidCallPolicy.action(open, confirmed, ringing, inCall, openToAnswer, mode, speaker)

    @Test fun screenOffOrWakeNeverChangesACall() {
        assertEquals(Action.NONE, action(open = false, confirmed = false))
        assertEquals(Action.NONE, action(open = true, confirmed = false, ringing = true))
    }

    @Test fun realLidOpenAnswersOnlyIfEnabledAndRinging() {
        assertEquals(Action.ANSWER, action(open = true, ringing = true))
        assertEquals(Action.NONE, action(open = true, ringing = true, openToAnswer = false))
        assertEquals(Action.NONE, action(open = true))
    }

    @Test fun realLidCloseRespectsRingingAndSpeakerExceptions() {
        assertEquals(Action.END, action(open = false))
        assertEquals(Action.NONE, action(open = false, ringing = true))
        assertEquals(Action.NONE, action(open = false, inCall = false))
        assertEquals(Action.NONE, action(open = false, mode = FLIP_CLOSE_END_NOT_SPEAKER, speaker = true))
        assertEquals(Action.END, action(open = false, mode = FLIP_CLOSE_END_NOT_SPEAKER))
    }
}

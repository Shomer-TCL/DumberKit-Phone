package com.shomer.phone.testing;

import android.content.ComponentName;
import android.content.Context;
import android.telecom.Connection;
import android.telecom.ConnectionRequest;
import android.telecom.ConnectionService;
import android.telecom.DisconnectCause;
import android.telecom.PhoneAccountHandle;
import android.telecom.TelecomManager;

import java.util.ArrayList;
import java.util.List;

/**
 * Calls without any hold capability, as Android builds them when a carrier's settings say "no hold" (Verizon), while a
 * hold request still reaches the line. What the line does with it is the mode: "accept", "ignore" or "fail".
 */
public class FakeLineService extends ConnectionService {
    static volatile String holdMode = "accept";
    private static final List<Line> LINES = new ArrayList<>();

    static PhoneAccountHandle line(Context context) {
        return new PhoneAccountHandle(new ComponentName(context, FakeLineService.class), "test-line");
    }

    static void endAll() {
        for (Line line : new ArrayList<>(LINES)) line.end(DisconnectCause.REMOTE);
    }

    @Override
    public Connection onCreateIncomingConnection(PhoneAccountHandle account, ConnectionRequest request) {
        Line line = new Line(holdMode);
        line.setAddress(request.getAddress(), TelecomManager.PRESENTATION_ALLOWED);
        line.setConnectionCapabilities(Connection.CAPABILITY_MUTE);
        line.setRinging();
        LINES.add(line);
        return line;
    }

    private static final class Line extends Connection {
        private final String mode;

        Line(String mode) {
            this.mode = mode;
        }

        @Override
        public void onAnswer(int videoState) {
            // A real line holds its own first call when the second is answered.
            for (Line other : LINES) if (other != this && other.getState() == STATE_ACTIVE) other.setOnHold();
            setActive();
        }

        @Override
        public void onHold() {
            if ("accept".equals(mode)) setOnHold();
            else if ("fail".equals(mode)) sendConnectionEvent("android.telecom.event.CALL_HOLD_FAILED", null);
        }

        @Override
        public void onUnhold() {
            setActive();
        }

        @Override
        public void onReject() {
            end(DisconnectCause.REJECTED);
        }

        @Override
        public void onDisconnect() {
            end(DisconnectCause.LOCAL);
        }

        void end(int cause) {
            LINES.remove(this);
            setDisconnected(new DisconnectCause(cause));
            destroy();
        }
    }
}

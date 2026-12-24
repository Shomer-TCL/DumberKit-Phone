package com.shomer.phone.testing;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.telecom.PhoneAccount;
import android.telecom.TelecomManager;

/** Drives {@link FakeLineService} from the emulator check: register, call (number, mode), end, unregister. */
public class FakeLineReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        TelecomManager telecom = context.getSystemService(TelecomManager.class);
        switch (String.valueOf(intent.getAction())) {
            case "register":
                telecom.registerPhoneAccount(PhoneAccount.builder(FakeLineService.line(context), "Test line")
                    .setCapabilities(PhoneAccount.CAPABILITY_CALL_PROVIDER)
                    .addSupportedUriScheme(PhoneAccount.SCHEME_TEL)
                    .build());
                break;
            case "call":
                Bundle call = new Bundle();
                call.putParcelable(TelecomManager.EXTRA_INCOMING_CALL_ADDRESS,
                    Uri.fromParts("tel", intent.getStringExtra("number"), null));
                FakeLineService.holdMode = intent.getStringExtra("mode");
                telecom.addNewIncomingCall(FakeLineService.line(context), call);
                break;
            case "end":
                FakeLineService.endAll();
                break;
            case "unregister":
                telecom.unregisterPhoneAccount(FakeLineService.line(context));
                break;
            default:
                throw new IllegalArgumentException("Unknown action " + intent.getAction());
        }
    }
}

package com.shomer.phone.testing;

import android.app.Activity;
import android.content.ContentValues;
import android.os.Build;
import android.os.Bundle;
import android.provider.CallLog.Calls;
import android.widget.TextView;
import java.util.Locale;

/** Debug-only synthetic call log, no calls are placed. DUMP protected, emulator-only. */
public final class CallHistoryFixtureActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView status = new TextView(this);
        setContentView(status);
        if (!(Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"))) {
            status.setText("CI history fixture refused");
            return;
        }
        status.setText("CI history fixture working");
        new Thread(() -> {
            try {
                long now = System.currentTimeMillis() + 100;
                int count = 0;
                for (int start = 0; start < 1200; start += 100) {
                    ContentValues[] batch = new ContentValues[100];
                    for (int index = start; index < start + 100; index++) {
                        ContentValues value = new ContentValues();
                        boolean exact = index == 0 || index == 200 || index == 400;
                        String number = exact ? "+12025550991"
                            : index == 1 ? "+442025550991"
                            : index == 2 ? "+12025550991"
                            : String.format(Locale.ROOT, "+1202556%04d", index);
                        value.put(Calls.NUMBER, number);
                        value.put(Calls.NUMBER_PRESENTATION, index == 2 ? Calls.PRESENTATION_RESTRICTED : Calls.PRESENTATION_ALLOWED);
                        value.put(Calls.DATE, now - index * 1000L);
                        value.put(Calls.TYPE, Calls.INCOMING_TYPE);
                        value.put(Calls.DURATION, exact ? 60 : 3);
                        value.put(Calls.NEW, 0);
                        value.put(Calls.IS_READ, 1);
                        batch[index - start] = value;
                    }
                    count += getContentResolver().bulkInsert(Calls.CONTENT_URI, batch);
                }
                final int total = count;
                runOnUiThread(() -> status.setText("CI history fixture ready " + total));
            } catch (Exception failure) {
                runOnUiThread(() -> status.setText("CI history fixture failed"));
            }
        }, "phone-history-fixture").start();
    }
}

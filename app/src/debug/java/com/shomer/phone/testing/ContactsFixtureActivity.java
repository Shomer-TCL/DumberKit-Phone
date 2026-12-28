package com.shomer.phone.testing;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;
import android.content.ContentProviderOperation;
import android.os.Build;
import android.provider.ContactsContract;
import android.provider.ContactsContract.CommonDataKinds.Phone;
import android.provider.ContactsContract.CommonDataKinds.StructuredName;
import android.provider.ContactsContract.Data;
import android.provider.ContactsContract.RawContacts;
import java.util.ArrayList;
import java.util.Locale;

/** Debug-only fixed synthetic corpus. DUMP-protected and refused outside a disposable emulator. */
public final class ContactsFixtureActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        final TextView status = new TextView(this);
        setContentView(status);
        if (!(Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish"))) {
            status.setText("CI fixture refused");
            return;
        }
        status.setText("CI fixture working");
        new Thread(() -> {
            try {
                for (int start = 0; start < 1000; start += 50) {
                    ArrayList<ContentProviderOperation> ops = new ArrayList<>();
                    for (int i = start; i < start + 50; i++) {
                        int raw = ops.size();
                        ops.add(ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                            .withValue(RawContacts.AGGREGATION_MODE, RawContacts.AGGREGATION_MODE_DISABLED).build());
                        ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI)
                            .withValueBackReference(Data.RAW_CONTACT_ID, raw)
                            .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                            .withValue(StructuredName.DISPLAY_NAME, i == 999 ? "Vvx Fixture Target" :
                                    String.format(Locale.ROOT, "Qxz Fixture %04d", i)).build());
                        ops.add(ContentProviderOperation.newInsert(Data.CONTENT_URI)
                            .withValueBackReference(Data.RAW_CONTACT_ID, raw)
                            .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                            .withValue(Phone.NUMBER, i == 999 ? "922000987651" :
                                    String.format(Locale.ROOT, "922000%06d", i))
                            .withValue(Phone.TYPE, Phone.TYPE_MOBILE).build());
                    }
                    getContentResolver().applyBatch(ContactsContract.AUTHORITY, ops);
                }
                runOnUiThread(() -> status.setText("CI fixture contacts ready 1000"));
            } catch (Exception ignored) {
                runOnUiThread(() -> status.setText("CI fixture failed"));
            }
        }, "phone-fixture-seed").start();
    }
}

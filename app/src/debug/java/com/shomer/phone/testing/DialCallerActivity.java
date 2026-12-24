package com.shomer.phone.testing;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.TextView;

/** Debug-only caller in a distinct Android task. Uses the same public dial intent as another app. */
public final class DialCallerActivity extends Activity {
    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView view = new TextView(this);
        view.setText("CI dial caller");
        setContentView(view);
        if (savedInstanceState == null) {
            startActivity(new Intent(Intent.ACTION_DIAL, Uri.parse("tel:77")).setPackage(getPackageName()));
        }
    }
}

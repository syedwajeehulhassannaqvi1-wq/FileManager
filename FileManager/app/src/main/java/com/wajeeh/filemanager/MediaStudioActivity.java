package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;


/** Media Studio (Audio & Video Editor): home screen with the Audio and Video sections. */
public class MediaStudioActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Media Studio (Audio & Video Editor)");

        ScrollView sv = new ScrollView(this);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        ll.setPadding(pad, pad, pad, pad);
        sv.addView(ll);

        TextView head = new TextView(this);
        head.setText("Media Studio (Audio & Video Editor)");
        head.setTextSize(22);
        head.setTextColor(0xFF000000);
        head.setPadding(0, 0, 0, pad);
        Util.setHeading(head);
        ll.addView(head);

        addButton(ll, "Audio", "Audio section: edit audio files of your phone",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openList("audio"); }
                });
        addButton(ll, "Video", "Video section: edit video files of your phone",
                new View.OnClickListener() {
                    @Override public void onClick(View v) { openList("video"); }
                });

        TextView hint = new TextView(this);
        hint.setText("Audio and Video files shared from other applications (Share, then Media Studio) "
                + "open directly in the editor. Your original file is never changed; every edit is "
                + "saved as a new file in the folder Media Studio on your internal storage.");
        hint.setTextSize(15);
        hint.setTextColor(0xFF444444);
        hint.setPadding(0, pad, 0, 0);
        ll.addView(hint);

        setContentView(sv);
    }

    private void openList(String type) {
        if (!hasAccess()) {
            Toast.makeText(this, "Please allow All files access for this app first", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(this, StudioListActivity.class);
        i.putExtra("type", type);
        startActivity(i);
    }

    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                    == android.content.pm.PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private void addButton(LinearLayout parent, String text, String desc, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setContentDescription(desc);
        b.setTextSize(20);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
        lp.bottomMargin = dp(10);
        parent.addView(b, lp);
    }
}

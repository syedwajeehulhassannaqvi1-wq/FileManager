package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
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

        addButton(ll, "Audio to Video", "Audio to Video: make a video from an audio file and your pictures",
                new View.OnClickListener() {
                    @Override public void onClick(View v) {
                        if (!hasAccess()) {
                            askAccess();
                            return;
                        }
                        startActivity(new Intent(MediaStudioActivity.this, SlideVideoActivity.class));
                    }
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

    private String waitingFor;   // section to open as soon as the permission is given

    private void openList(String type) {
        if (!hasAccess()) {
            waitingFor = type;
            askAccess();
            return;
        }
        waitingFor = null;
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

    /** Android 11+: the "All files access" screen. Older phones: the normal permission dialog. */
    private void askAccess() {
        DetailLog.toast(DetailLog.EDIT, this, "Please allow access to your files", Toast.LENGTH_LONG).show();
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable t) {
                try {
                    startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                } catch (Throwable t2) {
                    Logger.log("Cannot open all-files-access settings", t2);
                }
            }
        } else if (Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{android.Manifest.permission.READ_EXTERNAL_STORAGE,
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (waitingFor != null && hasAccess()) openList(waitingFor);
    }

    /** Back from the settings screen with the permission given: show the files at once. */
    @Override
    protected void onResume() {
        super.onResume();
        if (waitingFor != null && Build.VERSION.SDK_INT >= 30 && hasAccess()) openList(waitingFor);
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
        b.setOnClickListener(Tap.w(l));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
        lp.bottomMargin = dp(10);
        parent.addView(b, lp);
    }
}

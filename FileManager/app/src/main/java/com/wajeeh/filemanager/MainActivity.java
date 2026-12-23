package com.wajeeh.filemanager;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.TextView;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

import com.wajeeh.fmpdf.OcrLog;

import java.io.File;

public class MainActivity extends Activity {

    private boolean dialogShowing = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("File Manager");

        ScrollView sv = new ScrollView(this);
        LinearLayout ll = new LinearLayout(this);
        ll.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        ll.setPadding(pad, pad, pad, pad);
        sv.addView(ll);

        // Very first button at the top of the screen: opens the Navigation Drawer
        addButton(ll, "Navigation Drawer", new View.OnClickListener() {
            @Override public void onClick(View v) {
                showDrawer();
            }
        });

        // Row 1: Internal Storage | SD Card | Downloads
        addRow(ll, 18, new String[]{"Internal Storage", "SD Card", "Downloads"}, new float[]{1f, 1f, 1f},
                new View.OnClickListener[]{
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!hasAccess()) return;
                    openBrowser(Util.internalRoot(), "Internal Storage");
                }
            },
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!hasAccess()) return;
                    File sd = Util.sdCardRoot(MainActivity.this);
                    if (sd == null) {
                        Toast.makeText(MainActivity.this, "No SD card found", Toast.LENGTH_LONG).show();
                        Logger.log("SD card not found");
                    } else {
                        openBrowser(sd, "SD Card");
                    }
                }
            },
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!hasAccess()) return;
                    openBrowser(Util.downloadsDir(), "Download");
                }
            }});

        // Row 2: Video | Audio | Images | Documents
        addRow(ll, 15, new String[]{"Video", "Audio", "Images", "Documents"}, new float[]{1f, 1f, 1f, 1f},
                new View.OnClickListener[]{
            categoryClick("video"), categoryClick("audio"), categoryClick("images"), categoryClick("docs")});

        // Row 3: Reading Files | Media Studio (Audio & Video Editor) | Apps
        addRow(ll, 15, new String[]{"Reading Files", "Media Studio (Audio & Video Editor)", "Apps"},
                new float[]{1f, 1.6f, 1f},
                new View.OnClickListener[]{
            categoryClick("reading"),
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    if (!hasAccess()) return;
                    startActivity(new Intent(MainActivity.this, MediaStudioActivity.class));
                }
            },
            new View.OnClickListener() {
                @Override public void onClick(View v) {
                    startActivity(new Intent(MainActivity.this, AppsActivity.class));
                }
            }});

        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // On opening the app: first the normal permission dialogs (all in a row), then "All files access"
        if (!askedStartupPermissions) {
            askedStartupPermissions = true;
            if (requestStartupPermissions()) return; // hasAccess() continues in onRequestPermissionsResult
        }
        hasAccess();
    }

    private boolean askedStartupPermissions = false;

    /** Asks every normal (runtime) permission the app uses in one go. Returns true if a dialog was shown. */
    private boolean requestStartupPermissions() {
        if (Build.VERSION.SDK_INT < 23) return false;
        java.util.ArrayList<String> need = new java.util.ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 33) {
            need.add(Manifest.permission.READ_MEDIA_IMAGES);
            need.add(Manifest.permission.READ_MEDIA_VIDEO);
            need.add(Manifest.permission.READ_MEDIA_AUDIO);
            need.add(Manifest.permission.POST_NOTIFICATIONS);
            need.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        } else {
            need.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            if (Build.VERSION.SDK_INT < 30) need.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
            if (Build.VERSION.SDK_INT >= 29) need.add(Manifest.permission.ACCESS_MEDIA_LOCATION);
        }
        java.util.ArrayList<String> missing = new java.util.ArrayList<String>();
        for (String perm : need) {
            if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) missing.add(perm);
        }
        if (missing.isEmpty()) return false;
        requestPermissions(missing.toArray(new String[0]), 1);
        return true;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 1) hasAccess(); // next: "All files access" dialog if still needed
    }

    /** Navigation Drawer: a panel sliding in from the left with the Hidden Files checkbox (default unchecked). */
    private void showDrawer() {
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(Color.WHITE);
        int pad = dp(16);
        panel.setPadding(pad, pad * 2, pad, pad);

        TextView title = new TextView(this);
        title.setText("Navigation Drawer");
        title.setTextSize(22);
        title.setTextColor(Color.BLACK);
        title.setPadding(0, 0, 0, pad);
        Util.setHeading(title);
        panel.addView(title);

        Button trash = new Button(this);
        trash.setText("Trash");
        trash.setTextSize(18);
        trash.setAllCaps(false);
        trash.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                dlg.dismiss();
                startActivity(new Intent(MainActivity.this, TrashActivity.class));
            }
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64));
        tp.bottomMargin = pad;
        panel.addView(trash, tp);

        // Logs: ticked = OCR logs are saved and Share Logs is shown; not ticked = nothing is saved. Remembered.
        CheckBox logs = new CheckBox(this);
        logs.setText("Logs");
        logs.setTextSize(18);
        logs.setTextColor(Color.BLACK);
        logs.setMinHeight(dp(56));
        final android.content.SharedPreferences logPrefs = getSharedPreferences("ocr_log", MODE_PRIVATE);
        logs.setChecked(logPrefs.getBoolean("enabled", false));
        panel.addView(logs);
        final Button share = new Button(this);
        share.setText("Share Logs");
        share.setTextSize(18);
        share.setAllCaps(false);
        share.setVisibility(logs.isChecked() ? View.VISIBLE : View.GONE);
        share.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                shareOcrLogs();
            }
        });
        panel.addView(share, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(64)));
        logs.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                logPrefs.edit().putBoolean("enabled", checked).apply();
                share.setVisibility(checked ? View.VISIBLE : View.GONE);
            }
        });

        // Hidden files are no longer one global switch: every folder and section has its own
        // "Show Hidden Files" checkbox in More options (top right corner).
        TextView hint = new TextView(this);
        hint.setText("Hidden files and folders: open More options (top right corner) inside any folder "
                + "or section, such as Internal Storage, a folder, Images or Documents, and tick Show Hidden Files. "
                + "They are shown only in the folder or section you are in, and are hidden again "
                + "when you untick it.");
        hint.setTextSize(16);
        hint.setTextColor(0xFF444444);
        hint.setPadding(0, 0, 0, pad);
        panel.addView(hint);

        Button close = new Button(this);
        close.setText("Close");
        close.setAllCaps(false);
        close.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { dlg.dismiss(); }
        });
        panel.addView(close);

        ScrollView scroll = new ScrollView(this);   // so nothing is cut off with large text
        scroll.setBackgroundColor(Color.WHITE);
        scroll.addView(panel);
        dlg.setContentView(scroll);
        Window w = dlg.getWindow();
        if (w != null) {
            int sw = getResources().getDisplayMetrics().widthPixels;
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
            w.setLayout((int) (sw * 0.82f), WindowManager.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.START | Gravity.TOP);
        }
        dlg.show();
    }

    /** Puts all OCR reports into one text file and opens the share list. */
    private void shareOcrLogs() {
        new Thread(new Runnable() {
            @Override public void run() {
                String problem = null;
                File out = null;
                try {
                    File[] old = getCacheDir().listFiles();
                    if (old != null) {
                        for (File f : old) {
                            // keep recent ones: the other app may still be reading them
                            if (f.getName().startsWith("OCR_Logs_")
                                    && System.currentTimeMillis() - f.lastModified() > 60 * 60 * 1000L) f.delete();
                        }
                    }
                    out = new File(getCacheDir(), "OCR_Logs_" + new java.text.SimpleDateFormat(
                            "yyyy-MM-dd_HH-mm-ss", java.util.Locale.US).format(new java.util.Date()) + ".txt");
                    String phone = "Phone: " + Build.MANUFACTURER + " " + Build.MODEL + ", Android " + Build.VERSION.RELEASE;
                    if (OcrLog.combine(new File(getFilesDir(), "ocr_logs"), out, phone) == 0) {
                        problem = "No OCR logs yet. Keep Logs ticked, then open a PDF and press Text.";
                    }
                } catch (Throwable t) {
                    Logger.log("OCR log share error", t);
                    problem = "The logs could not be prepared";
                }
                final String message = problem;
                final File ready = out;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed()) return;
                        if (message != null) Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
                        else Util.share(MainActivity.this, ready);
                    }
                });
            }
        }).start();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private View.OnClickListener categoryClick(final String type) {
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (type.equals("audio") || type.equals("video") || type.equals("images")) {
                    if (!hasMediaAccess(type)) return;
                } else if (!hasAccess()) {
                    return;
                }
                openCategory(type);
            }
        };
    }

    /** One row of buttons side by side, first text on the left. */
    private void addRow(LinearLayout parent, int textSp, String[] texts, float[] weights, View.OnClickListener[] ls) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = dp(10);
        for (int i = 0; i < texts.length; i++) {
            Button b = new Button(this);
            b.setText(texts[i]);
            b.setTextSize(textSp);
            b.setAllCaps(false);
            b.setMinHeight(dp(88));
            b.setMinimumHeight(dp(88));
            b.setPadding(dp(4), dp(4), dp(4), dp(4));
            b.setOnClickListener(ls[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, weights[i]);
            if (i > 0) lp.leftMargin = dp(6);
            row.addView(b, lp);
        }
        parent.addView(row, rp);
    }

    private void addButton(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(20);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72));
        lp.bottomMargin = dp(10);
        parent.addView(b, lp);
    }

    private void openBrowser(File dir, String title) {
        Intent i = new Intent(this, BrowserActivity.class);
        i.putExtra("path", dir.getAbsolutePath());
        i.putExtra("title", title);
        startActivity(i);
    }

    private void openCategory(String type) {
        Intent i = new Intent(this, CategoryActivity.class);
        i.putExtra("type", type);
        startActivity(i);
    }

    /** Returns true if the app can read all files; otherwise asks for permission. */
    private boolean hasAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) return true;
            askAllFilesAccess();
            return false;
        } else if (Build.VERSION.SDK_INT >= 23) {
            if (checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED) return true;
            requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, 1);
            return false;
        }
        return true;
    }

    /**
     * Audio and Video only need the official media permission (Android 13+: READ_MEDIA_AUDIO /
     * READ_MEDIA_VIDEO, Android 6 to 12: READ_EXTERNAL_STORAGE). "All files access" also counts.
     */
    private boolean hasMediaAccess(String type) {
        if (Build.VERSION.SDK_INT < 23) return true;
        if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return true;
        String perm;
        if (Build.VERSION.SDK_INT >= 33) {
            perm = type.equals("video") ? Manifest.permission.READ_MEDIA_VIDEO
                    : type.equals("images") ? Manifest.permission.READ_MEDIA_IMAGES
                    : Manifest.permission.READ_MEDIA_AUDIO;
        } else {
            perm = Manifest.permission.READ_EXTERNAL_STORAGE;
        }
        if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) return true;
        requestPermissions(new String[]{perm}, 2);
        Toast.makeText(this, "Please allow access to your " + type
                + " files, then tap " + (type.equals("video") ? "Video" : type.equals("images") ? "Images" : "Audio") + " again",
                Toast.LENGTH_LONG).show();
        return false;
    }

    private void askAllFilesAccess() {
        if (dialogShowing) return;
        dialogShowing = true;
        new AlertDialog.Builder(this)
                .setTitle("Permission needed")
                .setMessage("To show all your files, please allow \"All files access\" for this app on the next screen.")
                .setCancelable(false)
                .setPositiveButton("OK", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        dialogShowing = false;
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
                    }
                })
                .setNegativeButton("Cancel", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        dialogShowing = false;
                    }
                })
                .show();
    }
}

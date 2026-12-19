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

        addButton(ll, "Internal Storage", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openBrowser(Util.internalRoot(), "Internal Storage");
            }
        });
        addButton(ll, "Memory Card", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                File sd = Util.sdCardRoot(MainActivity.this);
                if (sd == null) {
                    Toast.makeText(MainActivity.this, "No memory card found", Toast.LENGTH_LONG).show();
                    Logger.log("Memory card not found");
                } else {
                    openBrowser(sd, "Memory Card");
                }
            }
        });
        addButton(ll, "Downloads", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openBrowser(Util.downloadsDir(), "Download");
            }
        });
        addButton(ll, "Audio", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openCategory("audio");
            }
        });
        addButton(ll, "Video", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openCategory("video");
            }
        });
        addButton(ll, "Images", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openCategory("images");
            }
        });
        addButton(ll, "Documents", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openCategory("docs");
            }
        });
        addButton(ll, "Reading Files", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                openCategory("reading");
            }
        });

        addButton(ll, "Media Studio (Audio & Video Editor)", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                startActivity(new Intent(MainActivity.this, MediaStudioActivity.class));
            }
        });

        addButton(ll, "Apps", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, AppsActivity.class));
            }
        });
        addButton(ll, "Trash", new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!hasAccess()) return;
                startActivity(new Intent(MainActivity.this, TrashActivity.class));
            }
        });

        setContentView(sv);
    }

    @Override
    protected void onResume() {
        super.onResume();
        hasAccess();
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

        // Hidden files are no longer one global switch: every folder and section has its own
        // "Show Hidden Files" checkbox in More options (top right corner).
        TextView hint = new TextView(this);
        hint.setText("Hidden files and folders: open More options (top right corner) inside any folder "
                + "or section, such as Internal Storage, a folder, Audio or Video, and tick Show Hidden Files. "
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

        dlg.setContentView(panel);
        Window w = dlg.getWindow();
        if (w != null) {
            int sw = getResources().getDisplayMetrics().widthPixels;
            w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.WHITE));
            w.setLayout((int) (sw * 0.82f), WindowManager.LayoutParams.MATCH_PARENT);
            w.setGravity(Gravity.START | Gravity.TOP);
        }
        dlg.show();
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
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

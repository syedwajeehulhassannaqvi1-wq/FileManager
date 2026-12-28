package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Shows the logs (see {@link DetailLog}), newest first, for all or one section. */
public class LogsActivity extends Activity {

    private static final int SHOW_MAX = 2000;     // newest entries on screen; the file keeps everything
    private static final int COPY_MAX = 500;      // the clipboard cannot hold very long text

    private int loading;                          // only the newest load is shown

    private String section;                       // null = all
    private Button sectionButton;
    private TextView status;
    private ListView list;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Logs");
        if (savedInstanceState != null) section = savedInstanceState.getString("section");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        root.setPadding(pad, pad, pad, pad);

        sectionButton = button("", new View.OnClickListener() {
            @Override public void onClick(View v) { chooseSection(); }
        });
        root.addView(sectionButton);

        final CheckBox record = new CheckBox(this);
        record.setText("Record logs");
        record.setTextSize(16);
        record.setMinHeight((int) (56 * getResources().getDisplayMetrics().density));
        record.setChecked(DetailLog.isEnabled());
        record.setOnCheckedChangeListener(Tap.w(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                DetailLog.setEnabled(on);
                toast(on ? "Logs are now recorded" : "Logs are not recorded");
                refresh();
            }
        }));
        root.addView(record);

        LinearLayout row = new LinearLayout(this);
        row.addView(button("Copy", new View.OnClickListener() {
            @Override public void onClick(View v) { copy(); }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(button("Share", new View.OnClickListener() {
            @Override public void onClick(View v) { share(LogsActivity.this); }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(button("Delete log", new View.OnClickListener() {
            @Override public void onClick(View v) {
                confirmDelete(LogsActivity.this, new Runnable() {
                    @Override public void run() { refresh(); }
                });
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, pad / 2, 0, pad / 2);
        root.addView(status);

        list = new ListView(this);
        root.addView(list, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("section", section);
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setOnClickListener(Tap.w(l));
        return b;
    }

    private void refresh() {
        sectionButton.setText("Section: " + (section == null ? "All" : section));
        status.setText("Loading, please wait...");
        final int gen = ++loading;
        final String wanted = section;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<String> lines = DetailLog.read(wanted, SHOW_MAX);
                Collections.reverse(lines);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (gen == loading && !isFinishing()) showLines(lines);
                    }
                });
            }
        }).start();
    }

    private void showLines(List<String> lines) {
        list.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, lines));
        String s = lines.isEmpty() ? "Nothing recorded here yet." : lines.size() + " entries, newest first.";
        if (lines.size() == SHOW_MAX) s += " Older entries are in the file.";
        s += " File: Documents/" + Logger.FILE_NAME;
        if (!DetailLog.isEnabled()) s += ". Recording is off: tick Record logs.";
        status.setText(s);
    }

    private void chooseSection() {
        final List<String> names = new ArrayList<String>();
        names.add("All");
        Collections.addAll(names, DetailLog.SECTIONS);
        new AlertDialog.Builder(this)
                .setTitle("Section")
                .setItems(names.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        section = which == 0 ? null : names.get(which);
                        refresh();
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private static String join(List<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) sb.append(line).append('\n');
        return sb.toString();
    }

    private void copy() {
        List<String> lines = DetailLog.read(section, COPY_MAX);
        if (lines.isEmpty()) {
            toast("Nothing to copy");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Logs", join(lines)));
            toast("Copied the newest " + lines.size() + " entries");
        } catch (Throwable t) {
            Logger.log("Copy logs error", t);
            toast("Could not copy. Open the file in Documents.");
        }
    }

    /** Sends the log file to another app. Also used by the Navigation Drawer. */
    static void share(Activity a) {
        if (!Logger.file().isFile()) {
            Toast.makeText(a, "There is no log to share yet", Toast.LENGTH_LONG).show();
            return;
        }
        Util.share(a, Logger.file());
    }

    /** Asks first, then deletes the log file. Also used by the Navigation Drawer. */
    static void confirmDelete(final Activity a, final Runnable done) {
        new AlertDialog.Builder(a)
                .setTitle("Delete log")
                .setMessage("Delete the log file Documents/" + Logger.FILE_NAME + "? Your other files are not touched.")
                .setPositiveButton("Delete", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Toast.makeText(a, DetailLog.delete() ? "Log deleted"
                                : "Could not delete. Please allow All files access for this app.",
                                Toast.LENGTH_LONG).show();
                        if (done != null) done.run();
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void toast(String m) {
        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
    }
}

package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Apps: every app you downloaded (and a second button for the phone's default apps).
 * Tap = open the app. More = Share APK, Save APK, Play Store link, App info, Uninstall ...
 */
public class AppsActivity extends Activity implements RowAdapter.Listener {

    static class AppEntry {
        String label;
        String pkg;
        String version;
        boolean system;
        boolean launchable;
    }

    private final List<AppEntry> all = new ArrayList<AppEntry>();
    private final List<AppEntry> shown = new ArrayList<AppEntry>();
    private boolean showSystem = false;
    private boolean needReload = false;
    private boolean loading = false;

    private TextView status;
    private EditText search;
    private RowAdapter adapter;
    private ListView lv;
    private Button btnUser;
    private Button btnSys;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Apps");

        int pad = (int) (8 * getResources().getDisplayMetrics().density);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        btnUser = new Button(this);
        btnUser.setAllCaps(false);
        btnSys = new Button(this);
        btnSys.setAllCaps(false);
        row.addView(btnUser, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(btnSys, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        search = new EditText(this);
        search.setHint("Search apps");
        search.setSingleLine(true);
        search.setPadding(pad * 2, pad, pad * 2, pad);
        root.addView(search, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(pad * 2, pad, pad * 2, pad);
        root.addView(status, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        adapter = new RowAdapter(this, this);
        lv = new ListView(this);
        lv.setAdapter(adapter);
        root.addView(lv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        btnUser.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSystem = false;
                refresh();
            }
        }));
        btnSys.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                showSystem = true;
                refresh();
            }
        }));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { refresh(); }
            @Override public void afterTextChanged(Editable s) { }
        });

        load();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (needReload) {
            needReload = false;
            load();
        }
    }

    private void load() {
        if (loading) return;
        loading = true;
        status.setText("Loading apps, please wait...");
        new Thread(new Runnable() {
            @Override
            public void run() {
                final List<AppEntry> list = new ArrayList<AppEntry>();
                try {
                    PackageManager pm = getPackageManager();
                    List<ApplicationInfo> apps = pm.getInstalledApplications(0);
                    for (ApplicationInfo ai : apps) {
                        AppEntry e = new AppEntry();
                        e.pkg = ai.packageName;
                        CharSequence l = ai.loadLabel(pm);
                        e.label = l == null ? ai.packageName : l.toString();
                        e.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        e.launchable = pm.getLaunchIntentForPackage(ai.packageName) != null;
                        try {
                            e.version = pm.getPackageInfo(ai.packageName, 0).versionName;
                        } catch (Throwable ignored) {
                        }
                        list.add(e);
                    }
                } catch (Throwable t) {
                    Logger.log("Apps load error", t);
                }
                Collections.sort(list, new Comparator<AppEntry>() {
                    @Override
                    public int compare(AppEntry a, AppEntry b) {
                        return a.label.compareToIgnoreCase(b.label);
                    }
                });
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() {
                        all.clear();
                        all.addAll(list);
                        loading = false;
                        refresh();
                    }
                });
            }
        }).start();
    }

    private void refresh() {
        btnUser.setText(showSystem ? "Downloaded apps" : "Downloaded apps (showing)");
        btnSys.setText(showSystem ? "Default apps (showing)" : "Default apps");
        if (loading) return;
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        adapter.clear();
        for (AppEntry e : all) {
            if (e.system != showSystem) continue;
            if (showSystem && !e.launchable) continue; // default apps: only the ones you can open
            if (q.length() > 0 && !e.label.toLowerCase(Locale.ROOT).contains(q)
                    && !e.pkg.toLowerCase(Locale.ROOT).contains(q)) continue;
            shown.add(e);
            String v = (e.version == null || e.version.length() == 0) ? "" : ", version " + e.version;
            adapter.add(e.label + v + (e.launchable ? "" : ", cannot be opened"), e.label, true);
        }
        if (shown.isEmpty()) adapter.add("No apps found", "", false);
        status.setText((showSystem ? "Default apps: " : "Downloaded apps: ") + shown.size());
        adapter.notifyDataSetChanged();
        lv.setSelection(0);
    }

    @Override
    public void onOpen(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        AppEntry e = shown.get(pos);
        Intent i = getPackageManager().getLaunchIntentForPackage(e.pkg);
        if (i == null) {
            DetailLog.toast(DetailLog.APPS, this, "This app cannot be opened", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            startActivity(i);
        } catch (Throwable t) {
            DetailLog.toast(DetailLog.APPS, this, "Unable to open this app", Toast.LENGTH_LONG).show();
            Logger.log("Open app failed " + e.pkg, t);
        }
    }

    @Override
    public void onMore(int pos) {
        if (pos < 0 || pos >= shown.size()) return;
        final AppEntry e = shown.get(pos);
        final String[] labels = {
                "Open",
                "Share APK",
                "Save APK to Download folder",
                "Share Play Store link",
                "Open in Play Store",
                "Application Info",
                "Get Package Name",
                "Display Activities",
                "Uninstall (delete)"
        };
        new AlertDialog.Builder(this)
                .setTitle(e.label)
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        switch (which) {
                            case 0: openApp(e); break;
                            case 1: shareApk(e); break;
                            case 2: saveApk(e); break;
                            case 3: sharePlayLink(e); break;
                            case 4: openInPlayStore(e); break;
                            case 5: appInfo(e); break;
                            case 6: showPackageName(e); break;
                            case 7: displayComponents(e); break;
                            case 8: uninstall(e); break;
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }

    private void openApp(AppEntry e) {
        int i = shown.indexOf(e);
        if (i >= 0) onOpen(i);
    }

    // ---------------- APK ----------------

    private File buildApk(AppEntry e) throws Exception {
        PackageManager pm = getPackageManager();
        ApplicationInfo ai = pm.getApplicationInfo(e.pkg, 0);
        String clean = e.label.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("^_+|_+$", "");
        if (clean.length() == 0) clean = e.pkg;
        String ver = (e.version == null || e.version.length() == 0)
                ? "" : "_v" + e.version.replaceAll("[^A-Za-z0-9.]+", "_");
        File dir = new File(Util.downloadsDir(), "shared_apk");
        dir.mkdirs();

        boolean split = ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0;
        if (!split) {
            File out = new File(dir, clean + ver + ".apk");
            copyFile(new File(ai.sourceDir), out);
            return out;
        }
        // app made of several parts: put all parts together in one .apks file
        File out = new File(dir, clean + ver + ".apks");
        ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(out)));
        try {
            addToZip(zos, new File(ai.sourceDir), "base.apk");
            for (String s : ai.splitSourceDirs) {
                File f = new File(s);
                addToZip(zos, f, f.getName());
            }
        } finally {
            zos.close();
        }
        return out;
    }

    private void copyFile(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        try {
            Util.copyStream(in, out);
        } finally {
            in.close();
            out.close();
        }
    }

    private void addToZip(ZipOutputStream zos, File f, String name) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        InputStream in = new FileInputStream(f);
        try {
            Util.copyStream(in, zos);
        } finally {
            in.close();
        }
        zos.closeEntry();
    }

    private void shareApk(final AppEntry e) {
        final File[] result = new File[1];
        Work.run(this, "Preparing APK, please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                result[0] = buildApk(e);
                Logger.log("APK prepared: " + result[0].getAbsolutePath());
                return result[0].getName().endsWith(".apks")
                        ? "This app has several parts, so it was packed as an .apks file" : null;
            }
        }, new Runnable() {
            @Override
            public void run() {
                if (result[0] != null) Util.share(AppsActivity.this, result[0]);
            }
        });
    }

    private void saveApk(final AppEntry e) {
        Work.run(this, "Saving APK, please wait...", new Work.Job() {
            @Override
            public String run() throws Exception {
                File f = buildApk(e);
                Logger.log("APK saved: " + f.getAbsolutePath());
                return "Saved: Download/shared_apk/" + f.getName();
            }
        }, null);
    }

    // ---------------- Play Store / info / package ----------------

    private void sharePlayLink(AppEntry e) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_TEXT, "https://play.google.com/store/apps/details?id=" + e.pkg);
            startActivity(Intent.createChooser(i, "Share via"));
        } catch (Throwable t) {
            Logger.log("sharePlayLink error", t);
        }
    }

    private void openInPlayStore(AppEntry e) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + e.pkg));
            i.setPackage("com.android.vending");
            startActivity(i);
        } catch (ActivityNotFoundException ex) {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + e.pkg)));
            } catch (Throwable t) {
                DetailLog.toast(DetailLog.APPS, this, "Play Store is not available", Toast.LENGTH_LONG).show();
            }
        } catch (Throwable t) {
            Logger.log("openInPlayStore error", t);
        }
    }

    private void appInfo(AppEntry e) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
            i.setData(Uri.fromParts("package", e.pkg, null));
            startActivity(i);
        } catch (Throwable t) {
            DetailLog.toast(DetailLog.APPS, this, "Cannot open app info", Toast.LENGTH_LONG).show();
            Logger.log("appInfo error", t);
        }
    }

    private void showPackageName(final AppEntry e) {
        new AlertDialog.Builder(this)
                .setTitle("Package Name")
                .setMessage(e.pkg)
                .setPositiveButton("Copy", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("package", e.pkg));
                        DetailLog.toast(DetailLog.APPS, AppsActivity.this, "Copied", Toast.LENGTH_SHORT).show();
                    }
                }))
                .setNegativeButton("OK", null)
                .show();
    }

    private void uninstall(AppEntry e) {
        try {
            needReload = true;
            Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + e.pkg));
            startActivity(i);
        } catch (Throwable t) {
            DetailLog.toast(DetailLog.APPS, this, "Cannot uninstall this app", Toast.LENGTH_LONG).show();
            Logger.log("uninstall error", t);
        }
    }

    private void displayComponents(final AppEntry e) {
        final List<String> names = new ArrayList<String>();
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(e.pkg,
                    PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES
                            | PackageManager.GET_RECEIVERS | PackageManager.GET_PROVIDERS);
            if (pi.activities != null)
                for (ActivityInfo a : pi.activities) names.add("Activity: " + a.name);
            if (pi.services != null)
                for (ServiceInfo s : pi.services) names.add("Service: " + s.name);
            if (pi.receivers != null)
                for (ActivityInfo r : pi.receivers) names.add("Receiver: " + r.name);
            if (pi.providers != null)
                for (ProviderInfo p : pi.providers) names.add("Provider: " + p.name);
        } catch (Throwable t) {
            Logger.log("displayComponents error", t);
        }
        if (names.isEmpty()) {
            DetailLog.toast(DetailLog.APPS, this, "No components found", Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Components of " + e.label)
                .setItems(names.toArray(new String[0]), Tap.w(new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface d, int which) {
                        String item = names.get(which);
                        if (!item.startsWith("Activity: ")) return;
                        try {
                            Intent i = new Intent();
                            i.setComponent(new ComponentName(e.pkg, item.substring("Activity: ".length())));
                            startActivity(i);
                        } catch (Throwable t) {
                            DetailLog.toast(DetailLog.APPS, AppsActivity.this,
                                    "This screen cannot be opened (the app does not allow it)",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                }))
                .setNegativeButton("Close", null)
                .show();
    }
}

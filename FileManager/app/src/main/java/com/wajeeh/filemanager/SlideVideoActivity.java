package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import com.wajeeh.fmedit.MediaTranscoder;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicBoolean;

/** Audio to Video: choose a sound, choose pictures, check their order, make the video. */
public class SlideVideoActivity extends Activity {

    private static final int REQ_AUDIO = 1, REQ_PICTURES = 2;
    private static final String[] SHAPES = {"Landscape, 1920 by 1080", "Portrait for status, 1080 by 1920",
            "Square, 1080 by 1080", "Smaller file, 1280 by 720"};
    private static final int[][] SIZES = {{1920, 1080}, {1080, 1920}, {1080, 1080}, {1280, 720}};

    private String audioPath;
    private long audioUs;
    private final ArrayList<String> pictures = new ArrayList<String>();
    private File result;
    private final AtomicBoolean cancel = new AtomicBoolean(false);
    private boolean working;

    private Button audioBtn, listenBtn, picturesBtn, createBtn, cancelBtn, playBtn, shareBtn, trimBtn;
    private Spinner shape;
    private TextView status;
    private ArrayAdapter<String> adapter;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Audio to Video");
        if (state != null) {
            audioPath = state.getString("audio");
            pictures.addAll(ImagePickActivity.uris(state.getLongArray("pictures")));
            String r = state.getString("result");
            if (r != null) result = new File(r);
        }
        buildUi();
        if (audioPath != null) readLength();
        refresh();
    }

    private void buildUi() {
        int pad = (int) (12 * getResources().getDisplayMetrics().density);
        ListView list = new ListView(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(this);
        title.setText("Make a video from audio and pictures");
        title.setTextSize(20);
        Util.setHeading(title);
        head.addView(title);
        audioBtn = button(head, "1. Choose audio", new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(SlideVideoActivity.this, StudioListActivity.class);
                i.putExtra("type", "audio");
                i.putExtra(StudioListActivity.EXTRA_PICK, true);
                i.putExtra(StudioListActivity.EXTRA_SINGLE, true);
                startActivityForResult(i, REQ_AUDIO);
            }
        });
        listenBtn = button(head, "Listen to the chosen audio", new View.OnClickListener() {
            @Override public void onClick(View v) { Util.playFile(SlideVideoActivity.this, new File(audioPath)); }
        });
        picturesBtn = button(head, "2. Choose pictures", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivityForResult(new Intent(SlideVideoActivity.this, ImagePickActivity.class)
                        .putExtra(ImagePickActivity.EXTRA_PICKED, ImagePickActivity.ids(pictures)), REQ_PICTURES);
            }
        });
        TextView shapeLabel = new TextView(this);
        shapeLabel.setText("Video size");
        shapeLabel.setTextSize(16);
        head.addView(shapeLabel);
        shape = new Spinner(this);
        shape.setId(View.generateViewId());
        shapeLabel.setLabelFor(shape.getId());
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, SHAPES);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        shape.setAdapter(a);
        head.addView(shape);
        createBtn = button(head, "3. Create video", new View.OnClickListener() {
            @Override public void onClick(View v) { create(); }
        });
        cancelBtn = button(head, "Cancel", new View.OnClickListener() {
            @Override public void onClick(View v) {
                cancel.set(true);
                say("Stopping");
            }
        });
        status = new TextView(this);
        status.setTextSize(16);
        status.setPadding(0, pad, 0, pad);
        head.addView(status);
        playBtn = button(head, "Preview the new video", new View.OnClickListener() {
            @Override public void onClick(View v) { Util.playFile(SlideVideoActivity.this, result); }
        });
        shareBtn = button(head, "Share the new video", new View.OnClickListener() {
            @Override public void onClick(View v) { Util.share(SlideVideoActivity.this, result); }
        });
        trimBtn = button(head, "Auto Trim the new video into 90 second parts", new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(SlideVideoActivity.this, AutoTrimActivity.class)
                        .setData(Uri.fromFile(result)).putExtra("name", result.getName()).putExtra("video", true));
            }
        });
        list.setItemsCanFocus(true);
        list.addHeaderView(head, null, false);
        adapter = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, new ArrayList<String>());
        list.setAdapter(adapter);
        list.setOnItemClickListener(Tap.w(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                if (!working && pos >= 1 && pos <= pictures.size()) pictureMenu(pos - 1);
            }
        }));
        setContentView(list);
    }

    private Button button(LinearLayout parent, String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(18);
        b.setOnClickListener(Tap.w(l));
        parent.addView(b, new LinearLayout.LayoutParams(-1, -2));
        return b;
    }

    private static void show(View v, boolean on) {
        v.setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void say(String text) {
        DetailLog.add(DetailLog.TRIM, text);
        status.setText(text);
        status.announceForAccessibility(text);
    }

    private void readNames() {
        if (names.keySet().containsAll(pictures)) return;
        try {
            Uri table = android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
            Cursor c = getContentResolver().query(table, new String[]{"_id", "_display_name"}, null, null, null);
            if (c != null) {
                try {
                    while (c.moveToNext()) {
                        if (c.getString(1) == null) continue;
                        names.put(android.content.ContentUris.withAppendedId(table, c.getLong(0)).toString(),
                                c.getString(1));
                    }
                } finally {
                    c.close();
                }
            }
        } catch (Throwable t) {
            Logger.log("Picture names unknown", t);   // the names are only for the list
        }
        for (String u : pictures) if (!names.containsKey(u)) names.put(u, "picture");
    }

    private final java.util.HashMap<String, String> names = new java.util.HashMap<String, String>();

    private void refresh() {
        audioBtn.setText(audioPath == null ? "1. Choose audio" : "1. Audio: " + new File(audioPath).getName()
                + (audioUs > 0 ? ", " + SplitPlan.clock(audioUs) : "") + ". Tap to change");
        picturesBtn.setText(pictures.isEmpty() ? "2. Choose pictures"
                : "2. " + pictures.size() + " pictures chosen. Tap to add or remove");
        audioBtn.setEnabled(!working);
        picturesBtn.setEnabled(!working);
        shape.setEnabled(!working);
        show(listenBtn, audioPath != null && !working);
        show(createBtn, !working);
        show(cancelBtn, working);
        boolean done = result != null && result.isFile() && !working;
        show(playBtn, done);
        show(shareBtn, done);
        show(trimBtn, done);
        adapter.setNotifyOnChange(false);
        adapter.clear();
        readNames();
        long[] t = SplitPlan.slideStarts(audioUs, Math.max(1, pictures.size()));
        for (int i = 0; i < pictures.size(); i++) {
            String u = pictures.get(i);
            adapter.add("Picture " + (i + 1) + " of " + pictures.size() + ", " + names.get(u)
                    + (audioUs > 0 ? ", shown from " + SplitPlan.clock(t[i]) + " to " + SplitPlan.clock(t[i + 1]) : ""));
        }
        adapter.notifyDataSetChanged();
    }

    private void readLength() {
        audioUs = 0;
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(audioPath);
            audioUs = Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)) * 1000L;
        } catch (Throwable t) {
            Logger.log("Audio length unknown", t);
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
    }

    private void pictureMenu(final int i) {
        final String[] items = {"View picture", "Move earlier", "Move later", "Move to the start", "Remove"};
        new AlertDialog.Builder(this).setTitle("Picture " + (i + 1) + " of " + pictures.size())
                .setItems(items, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (w == 0) {
                            view(i);
                            return;
                        }
                        String said;
                        if (w == 1 && i > 0) {
                            Collections.swap(pictures, i, i - 1);
                            said = "Moved to position " + i;
                        } else if (w == 2 && i < pictures.size() - 1) {
                            Collections.swap(pictures, i, i + 1);
                            said = "Moved to position " + (i + 2);
                        } else if (w == 3) {
                            pictures.add(0, pictures.remove(i));
                            said = "Moved to the start";
                        } else if (w == 4) {
                            pictures.remove(i);
                            said = "Removed";
                        } else {
                            said = "It cannot move further";
                        }
                        refresh();
                        say(said);
                    }
                }))
                .setNegativeButton("Close", null).show();
    }

    private void view(int i) {
        ImageView v = new ImageView(this);
        try {
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            Uri u = Uri.parse(pictures.get(i));
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                android.graphics.BitmapFactory.decodeStream(in, null, o);
            }
            o.inSampleSize = 1;
            while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 1600) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            try (java.io.InputStream in = getContentResolver().openInputStream(u)) {
                v.setImageBitmap(android.graphics.BitmapFactory.decodeStream(in, null, o));
            }
        } catch (Throwable t) {
            Logger.log("Picture cannot be shown", t);
            say("This picture cannot be shown");
            return;
        }
        v.setAdjustViewBounds(true);
        v.setContentDescription("Preview of picture " + (i + 1) + ", " + names.get(pictures.get(i)));
        new AlertDialog.Builder(this).setTitle("Picture " + (i + 1)).setView(v)
                .setPositiveButton("Close", null).show();
    }

    private void create() {
        DetailLog.add(DetailLog.TRIM, "Create video pressed: " + pictures.size() + " pictures, audio " + audioPath);
        if (audioPath == null || !new File(audioPath).isFile()) {
            say("First choose an audio file");
            return;
        }
        if (pictures.isEmpty()) {
            say("First choose at least one picture");
            return;
        }
        File dir = new File(Util.internalRoot(), "Media Studio");
        dir.mkdirs();
        long need = new File(audioPath).length() + audioUs / 1000000L * 750000L;
        if (dir.getUsableSpace() > 0 && dir.getUsableSpace() < need / 4) {
            say("Not enough free space. Please free some space and try again.");
            return;
        }
        String n = new File(audioPath).getName();
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        final File out = Util.uniqueFile(dir, n + " - video.mp4");
        final int[] size = SIZES[shape.getSelectedItemPosition()];
        final ArrayList<Uri> uris = new ArrayList<Uri>();
        for (String s : pictures) uris.add(Uri.parse(s));
        final Uri sound = Uri.fromFile(new File(audioPath));
        cancel.set(false);
        working = true;
        result = null;
        refresh();
        say("Making the video, please wait");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        KeepAliveService.begin(this, "slidevideo", "Making a video", false, SlideVideoActivity.class,
                new Runnable() {
                    @Override public void run() {
                        cancel.set(true);
                    }
                });
        new Thread(new Runnable() {
            @Override public void run() {
                final long began = DetailLog.begin(DetailLog.TRIM, "Audio to Video " + out.getName());
                Throwable error = null;
                try {
                    new SlideVideoMaker(getApplicationContext(), cancel, new SlideVideoMaker.Progress() {
                        private int quarter = 0;

                        @Override public void onProgress(final int p) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    status.setText("Making the video, " + p + " percent done");
                                    if (p / 25 > quarter) {
                                        quarter = p / 25;
                                        status.announceForAccessibility(p + " percent done");
                                    }
                                }
                            });
                        }
                    }).make(uris, sound, size[0], size[1], out);
                } catch (Throwable t) {
                    error = t;
                }
                final Throwable e = error;
                if (e == null) DetailLog.worked(DetailLog.TRIM, "Audio to Video", began);
                else if (e instanceof MediaTranscoder.CancelledException) {
                    DetailLog.cancelled(DetailLog.TRIM, "Audio to Video", began);
                } else DetailLog.failed(DetailLog.TRIM, "Audio to Video", began, String.valueOf(e));
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        KeepAliveService.end(getApplicationContext(), "slidevideo");
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        working = false;
                        if (isDestroyed()) return;
                        if (e == null) {
                            result = out;
                            Util.changeStamp = System.currentTimeMillis();
                            Util.scanPath(SlideVideoActivity.this, out.getAbsolutePath());
                            refresh();
                            say("Video saved in the folder Media Studio: " + out.getName());
                        } else {
                            refresh();
                            if (e instanceof MediaTranscoder.CancelledException) say("Cancelled");
                            else {
                                Logger.log("Audio to Video failed", e);
                                say("The video could not be made: " + e.getMessage());
                            }
                        }
                    }
                });
            }
        }).start();
    }

    @Override
    protected void onActivityResult(int request, int code, Intent data) {
        super.onActivityResult(request, code, data);
        if (code != RESULT_OK || data == null) return;
        if (request == REQ_AUDIO) {
            ArrayList<String> p = data.getStringArrayListExtra(StudioListActivity.EXTRA_PATHS);
            if (p == null || p.isEmpty()) return;
            audioPath = p.get(0);
            readLength();
        } else if (request == REQ_PICTURES) {
            long[] p = data.getLongArrayExtra(ImagePickActivity.EXTRA_PICKED);
            if (p == null) return;
            pictures.clear();
            pictures.addAll(ImagePickActivity.uris(p));
        }
        result = null;
        refresh();
    }

    @Override
    public void onBackPressed() {
        if (!working) {
            super.onBackPressed();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Stop making the video?")
                .setPositiveButton("Stop", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancel.set(true);
                    }
                }))
                .setNegativeButton("Continue", null).show();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString("audio", audioPath);
        out.putLongArray("pictures", ImagePickActivity.ids(pictures));
        if (result != null) out.putString("result", result.getAbsolutePath());
    }

    @Override
    protected void onDestroy() {
        if (isFinishing()) cancel.set(true);
        super.onDestroy();
    }
}

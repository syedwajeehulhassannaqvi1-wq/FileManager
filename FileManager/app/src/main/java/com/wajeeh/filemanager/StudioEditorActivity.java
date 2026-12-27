package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import com.wajeeh.fmedit.MediaTranscoder;
import com.wajeeh.fmengine.FmPlayer;
import com.wajeeh.fmengine.FmVideoLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import android.widget.SeekBar;
import android.widget.AdapterView;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.Locale;

/**
 * Media Studio editor. Looks like the player (Play/Pause on top, Back 10 s left, Forward 10 s right)
 * and adds Start/End markers with their own millisecond and minute settings, trim, delete between
 * markers, compress and (video only) mute. The original file is never changed: every result is
 * saved as a new file in the folder "Media Studio". Everything is done by our own engines: the preview by
 * fmengine (FmPlayer), cutting / joining / speed / size / bitrate by fmedit (MediaTranscoder), and the sound
 * effects by AudioShrinker. No third-party media library is used.
 */
public class StudioEditorActivity extends Activity {

    /** Unit combo box, and one amount combo box per unit; only the chosen unit's amount box is shown. */
    private class Picker {
        final Spinner unit;
        final Spinner[] amount = new Spinner[3];

        Picker(final LinearLayout row, final String n, int unitAt, int amountAt, final Runnable changed) {
            unit = combo(row, StepTime.UNITS, n + " unit");
            for (int u = 0; u < 3; u++) {
                String[] values = new String[StepTime.MAX[u]];
                for (int i = 0; i < values.length; i++) values[i] = String.valueOf(i + 1);
                amount[u] = combo(row, values, n + " " + StepTime.UNITS[u] + " amount");
            }
            amount[unitAt].setSelection(amountAt - 1);
            unit.setSelection(unitAt);
            AdapterView.OnItemSelectedListener l = new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> p, View v, int i, long id) {
                    int at = unit.getSelectedItemPosition();
                    unit.setContentDescription(n + " unit, " + StepTime.UNITS[at]);
                    for (int u = 0; u < 3; u++) {
                        show(amount[u], u == at);
                        amount[u].setContentDescription(n + " amount, "
                                + (amount[u].getSelectedItemPosition() + 1) + " " + StepTime.UNITS[u]);
                    }
                    if (changed != null) changed.run();
                }

                @Override public void onNothingSelected(AdapterView<?> p) {
                }
            };
            unit.setOnItemSelectedListener(l);
            for (Spinner a : amount) a.setOnItemSelectedListener(l);
            for (int u = 0; u < 3; u++) show(amount[u], u == unitAt);
        }

        private Spinner combo(LinearLayout row, String[] values, String prompt) {
            Spinner sp = new Spinner(StudioEditorActivity.this);
            sp.setPrompt(prompt);
            sp.setContentDescription(prompt);
            sp.setMinimumHeight(dp(48));
            ArrayAdapter<String> a = new ArrayAdapter<String>(StudioEditorActivity.this,
                    android.R.layout.simple_spinner_item, values);
            a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            sp.setAdapter(a);
            if (row.getOrientation() == LinearLayout.HORIZONTAL) row.addView(sp, weight());
            else row.addView(sp, matchWrap());
            return sp;
        }

        long ms() {
            int u = unit.getSelectedItemPosition();
            return StepTime.ms(u, amount[u].getSelectedItemPosition() + 1);
        }

        String describe() {
            int u = unit.getSelectedItemPosition();
            return (amount[u].getSelectedItemPosition() + 1) + " " + StepTime.UNITS[u];
        }
    }

    /** Settings of one marker in Fine marker settings. */
    private static class Group {
        final String name;
        Picker picker;

        Group(String name) {
            this.name = name;
        }

        long step() {
            return picker.ms();
        }

        String describe() {
            return picker.describe();
        }
    }

    /** The length or position is not known. */
    private static final long UNKNOWN = -1;

    private FmPlayer player;
    private Uri uri;
    private String fileName = "media";
    private boolean hasVideo = false;
    private boolean isVideoKnown = false;

    private long startMs = -1;
    private long endMs = -1;
    private long previewEnd = -1;

    private Button playBtn;
    private Button muteBtn;
    private Button extractBtn, volumeBtn, fadeBtn, speedBtn, joinBtn;
    private Button pictureBtn, grabBtn, autoTrimBtn;
    private LinearLayout frameRow;
    private String sizeText;

    // a list of tools, and each tool shows only what it needs
    private static final int MENU = 0, TRIM = 1, CUT = 2, JOIN = 3, PICTURE = 4, SPEED = 5, VOLUME = 6, FADE = 7,
            MUTE = 8, EXTRACT = 9, COMPRESS = 10, GRAB = 11;
    private static final String[] TOOL_NAMES = {"", "Trim video", "Remove a part from the middle", "Join videos",
            "Turn, mirror and picture shape", "Change speed", "Volume", "Fade in and fade out", "Mute video",
            "Extract the sound", "Reduce file size", "Save a picture from the video"};
    private static final String[] TOOL_HELP = {"",
            "Set the markers, then use Delete or Center Delete. Nothing is saved until you press Save. Auto Trim needs no markers: it splits the whole file into parts of the time you choose.",
            "Set the Start Marker and the End Marker, then press Delete Between Markers at the bottom.",
            "Press Join with other videos and choose the videos to add after this one. Whole videos are joined.",
            "Press the button to choose how the picture is changed. Without markers the whole video is changed.",
            "Press the button to choose the speed. Without markers the whole video is used.",
            "Press the button to choose how loud. Without markers the whole video is used.",
            "Press the button to choose the fade. Without markers the whole video is used.",
            "Press Mute video to remove the sound. Without markers the whole video is used.",
            "Press the button to save the sound as an audio file. Without markers the whole sound is used.",
            "Press the button to make a smaller file. Without markers the whole video is used.",
            "Go to the wanted moment, then save that picture as an image."};
    private int tool = MENU;
    private int markerTool = MENU;           // the tool the markers were set in
    private Button trimBtn, previewBtn, clearBtn, compressBtn, delBtn, backBtn;
    private TextView toolHeading, toolHelp, editHeading, customLabel;
    private Button rewBtn, fwdBtn;
    private LinearLayout menuBox, customRow, markerBox, bottomBar, rootBox;
    private RadioGroup customChoice;
    private Button fineBtn;
    private boolean fineOpen = false;
    private ScrollView scroller;
    private TextView info;
    private FmVideoLayout videoView;
    private RadioButton useStart;
    // the Trim tool: temporary edits, its own top and bottom panels and its sliders
    private TrimTimeline timeline;
    private LinearLayout trimTop, trimBottom, trimSliders, trimOuter;
    private long lastJumpTo = -1, lastJumpAt = 0;
    private volatile boolean wavKeptRealLength = false;
    private long trimExpectedMs = 0;   // length the person selected, compared with the saved file
    private SeekBar posBar, startBar, endBar;
    private Picker startStep, endStep;
    private Group startG;
    private Group endG;

    private AlertDialog progressDlg;
    private boolean exporting = false;
    private String lastInfo = "";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (tool == TRIM) followTimeline();
            updateInfo();
            if (previewEnd >= 0 && player != null && position() >= previewEnd) {
                player.pause();
                previewEnd = -1;
                announce("Preview finished");
            }
            handler.postDelayed(this, tool == TRIM ? 50 : 500);
        }
    };

    // ------------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        uri = findUri();
        if (uri == null) {
            DetailLog.toast(DetailLog.EDIT, this, "No file to edit", Toast.LENGTH_LONG).show();
            Logger.log("Media Studio started without a file");
            finish();
            return;
        }
        fileName = displayName(uri);
        setTitle("Edit: " + fileName);
        DetailLog.add(DetailLog.EDIT, "Editing file: " + fileName);
        Logger.log("Media Studio edit: " + uri);

        buildUi();
        startPlayer();
    }

    private Uri findUri() {
        try {
            String path = getIntent().getStringExtra("path");
            if (path != null) return Uri.fromFile(new File(path));
            Uri u = getIntent().getData();
            if (u != null) return u;
            if (Intent.ACTION_SEND_MULTIPLE.equals(getIntent().getAction())) {
                ArrayList<Uri> list = getIntent().getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (list != null && !list.isEmpty()) return list.get(0);
            }
            return (Uri) getIntent().getParcelableExtra(Intent.EXTRA_STREAM);
        } catch (Throwable t) {
            Logger.log("Media Studio findUri error", t);
            return null;
        }
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

    private Button makeButton(String text, String desc, float size) {
        Button b = new Button(this);
        b.setText(text);
        b.setContentDescription(desc);
        b.setTextSize(size);
        b.setAllCaps(false);
        return b;
    }

    private TextView makeLabel(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(16);
        t.setTextColor(0xFF000000);
        t.setPadding(dp(4), dp(8), dp(4), 0);
        return t;
    }

    private TextView makeHeading(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(20);
        t.setTextColor(0xFF000000);
        t.setPadding(dp(4), dp(18), dp(4), dp(4));
        Util.setHeading(t);
        return t;
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    private void buildUi() {
        int pad = dp(12);
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        sv.addView(root);
        outer.addView(sv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        rootBox = root;
        scroller = sv;

        // ---- back button and name of the open tool, or the list of tools
        backBtn = makeButton("Back to all tools", "Back to all tools", 18);
        root.addView(backBtn, matchWrap());
        toolHeading = makeHeading("");
        root.addView(toolHeading, matchWrap());
        toolHelp = makeLabel("");
        root.addView(toolHelp, matchWrap());
        menuBox = new LinearLayout(this);
        menuBox.setOrientation(LinearLayout.VERTICAL);
        TextView menuHeading = makeHeading("Video editing tools");
        menuBox.addView(menuHeading, matchWrap());
        for (int i = TRIM; i <= GRAB; i++) {
            final int which = i;
            Button b = makeButton(TOOL_NAMES[i], TOOL_NAMES[i], 18);
            b.setOnClickListener(Tap.w(new View.OnClickListener() {
                @Override public void onClick(View v) { openTool(which); }
            }));
            menuBox.addView(b, matchWrap());
        }
        root.addView(menuBox, matchWrap());
        backBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { openTool(MENU); }
        }));

        // ---- same order as the normal player: Back 10 s on the left, Play/Pause, Forward 10 s on the right
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        Button rew = rewBtn = makeButton("Back 10 s", "Rewind 10 seconds", 16);
        playBtn = makeButton("Pause", "Pause", 16);
        Button fwd = fwdBtn = makeButton("Forward 10 s", "Forward 10 seconds", 16);
        row.addView(rew, weight());
        row.addView(playBtn, weight());
        row.addView(fwd, weight());
        root.addView(row, matchWrap());

        // ---- two extra buttons: custom back / custom forward (use the milliseconds / minutes settings)
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        Button cRew = makeButton("Custom Back", "Custom rewind by the selected time", 16);
        Button cFwd = makeButton("Custom Forward", "Custom forward by the selected time", 16);
        row2.addView(cRew, weight());
        row2.addView(cFwd, weight());
        root.addView(row2, matchWrap());
        customRow = row2;

        // ---- video only: one picture back / forward, to place a marker exactly
        frameRow = new LinearLayout(this);
        frameRow.setOrientation(LinearLayout.HORIZONTAL);
        Button prevPic = makeButton("Previous picture", "Previous picture, one frame back", 16);
        Button nextPic = makeButton("Next picture", "Next picture, one frame forward", 16);
        frameRow.addView(prevPic, weight());
        frameRow.addView(nextPic, weight());
        root.addView(frameRow, matchWrap());
        prevPic.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { stepPicture(-1); }
        }));
        nextPic.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { stepPicture(1); }
        }));

        customLabel = makeLabel("Custom Back and Custom Forward use the settings of:");
        root.addView(customLabel);
        RadioGroup rg = new RadioGroup(this);
        rg.setOrientation(RadioGroup.VERTICAL);
        useStart = new RadioButton(this);
        Tap.box(useStart);
        useStart.setText("Start Marker settings");
        useStart.setTextSize(16);
        useStart.setId(View.generateViewId());
        RadioButton useEnd = new RadioButton(this);
        Tap.box(useEnd);
        useEnd.setText("End Marker settings");
        useEnd.setTextSize(16);
        useEnd.setId(View.generateViewId());
        rg.addView(useStart);
        rg.addView(useEnd);
        useStart.setChecked(true);
        root.addView(rg, matchWrap());
        customChoice = rg;

        info = new TextView(this);
        info.setTextSize(16);
        info.setTextColor(0xFF000000);
        info.setPadding(dp(4), dp(10), dp(4), dp(10));
        root.addView(info, matchWrap());

        trimSliders = new LinearLayout(this);
        trimSliders.setOrientation(LinearLayout.VERTICAL);
        posBar = addSlider("Playback position", 0);
        startBar = addSlider("Start Marker", 1);
        endBar = addSlider("End Marker", 2);
        root.addView(trimSliders, matchWrap());

        videoView = new FmVideoLayout(this);
        videoView.setVisibility(View.GONE);
        videoView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        root.addView(videoView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(200)));

        // ---- Start Marker settings
        markerBox = new LinearLayout(this);   // added to the screen further down, after the actions
        markerBox.setOrientation(LinearLayout.VERTICAL);
        startG = new Group("Start");
        markerBox.addView(makeHeading("Start Marker settings"));
        addMarkerSettings(markerBox, startG, true);

        // ---- End Marker settings
        endG = new Group("End");
        markerBox.addView(makeHeading("End Marker settings"));
        addMarkerSettings(markerBox, endG, false);

        // ---- editing actions
        editHeading = makeHeading("Editing");
        root.addView(editHeading);
        trimBtn = makeButton("Trim: keep only the part between the markers",
                "Trim. Keep only the part between the Start Marker and the End Marker", 16);
        root.addView(trimBtn, matchWrap());
        autoTrimBtn = makeButton("Auto Trim",
                "Auto Trim. Split the whole file into parts of the time you choose", 16);
        root.addView(autoTrimBtn, matchWrap());
        autoTrimBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (!checkReady()) return;
                player.pause();
                startActivity(new Intent(StudioEditorActivity.this, AutoTrimActivity.class)
                        .setData(uri).putExtra("name", fileName).putExtra("video", isVideoFile()));
            }
        }));
        previewBtn = makeButton("Preview the part between the markers",
                "Preview. Play only the part between the Start Marker and the End Marker", 16);
        root.addView(previewBtn, matchWrap());
        clearBtn = makeButton("Clear both markers", "Clear Start Marker and End Marker", 16);
        root.addView(clearBtn, matchWrap());
        compressBtn = makeButton("Reduce file size (compress)",
                "Reduce the size of this file", 16);
        root.addView(compressBtn, matchWrap());
        // Mute exists for video only (audio has no mute option)
        muteBtn = makeButton("Mute video (remove the sound completely)",
                "Mute video. Remove the sound of this video completely", 16);
        muteBtn.setVisibility(View.GONE);
        root.addView(muteBtn, matchWrap());
        extractBtn = makeButton("Extract the sound (save it as an audio file)",
                "Extract the sound of this video and save it as an audio file", 16);
        root.addView(extractBtn, matchWrap());
        volumeBtn = makeButton("Volume: make louder or quieter",
                "Volume. Make the sound louder or quieter", 16);
        root.addView(volumeBtn, matchWrap());
        fadeBtn = makeButton("Fade in and fade out",
                "Fade in and fade out. The sound slowly starts or slowly ends", 16);
        root.addView(fadeBtn, matchWrap());
        speedBtn = makeButton("Change speed (faster or slower)",
                "Change the speed. The voice keeps its pitch", 16);
        root.addView(speedBtn, matchWrap());
        pictureBtn = makeButton("Turn, mirror or cut the picture shape",
                "Turn, mirror or cut the shape of the video picture", 16);
        root.addView(pictureBtn, matchWrap());
        grabBtn = makeButton("Save this picture as an image",
                "Save the picture at the current position as an image file", 16);
        root.addView(grabBtn, matchWrap());
        joinBtn = makeButton("Join with other audio files", "Join with other files into one file", 16);
        root.addView(joinBtn, matchWrap());
        pictureBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doPicture(); }
        }));
        grabBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doGrab(); }
        }));

        // ---- marker fine tuning and custom back / forward: closed until asked for
        fineBtn = makeButton("Fine marker settings", "Fine marker settings", 16);
        root.addView(fineBtn, matchWrap());
        root.removeView(customRow);
        root.removeView(customLabel);
        root.removeView(customChoice);
        root.addView(customRow, matchWrap());
        root.addView(customLabel);
        root.addView(customChoice, matchWrap());
        root.addView(markerBox, matchWrap());
        fineBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                fineOpen = !fineOpen;
                showTool();
                fineBtn.announceForAccessibility(fineOpen ? "Settings are shown below" : "Settings are closed");
            }
        }));

        // ---- bottom of the screen: Start Marker, End Marker, Delete between markers
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(dp(4), dp(4), dp(4), dp(4));
        Button startBtn = makeButton("Start Marker", "Start Marker. Set the starting point at the current position", 14);
        Button endBtn = makeButton("End Marker", "End Marker. Set the ending point at the current position", 14);
        delBtn = makeButton("Delete Between Markers",
                "Delete the part between the Start Marker and the End Marker", 14);
        bottom.addView(startBtn, weight());
        bottom.addView(endBtn, weight());
        bottom.addView(delBtn, weight());
        outer.addView(bottom, matchWrap());
        bottomBar = bottom;
        buildTrimPanels(outer);
        updateTypeButtons();

        setContentView(outer);

        // ---- clicks
        playBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (player == null) return;
                previewEnd = -1;
                if (player.isPlaying()) {
                    player.pause();
                } else {
                    // Trim: after the last kept moment, Play starts again from the beginning of the result
                    if (tool == TRIM && timeline != null && timeline.jumpFrom(player.getTimeMs()) == -2) {
                        player.seekTo(timeline.toSource(0));
                    }
                    player.play();   // at the end of the file it starts again from the beginning
                }
            }
        }));
        rew.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { moveBy(-10000, "Back 10 seconds"); }
        }));
        fwd.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { moveBy(10000, "Forward 10 seconds"); }
        }));
        cRew.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { customMove(-1); }
        }));
        cFwd.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { customMove(1); }
        }));
        startBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (player == null) return;
                startMs = player.getTimeMs();
                announce("Start marker set at " + fmt(startMs));
                updateInfo();
            }
        }));
        endBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (player == null) return;
                endMs = player.getTimeMs();
                announce("End marker set at " + fmt(endMs));
                updateInfo();
            }
        }));
        delBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doDeleteBetween(); }
        }));
        trimBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doTrim(); }
        }));
        previewBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doPreview(); }
        }));
        clearBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startMs = -1;
                endMs = -1;
                if (tool == TRIM && timeline != null) {   // in Trim the markers go back to both ends
                    startMs = 0;
                    endMs = timeline.length();
                    syncSliders();
                }
                announce("Both markers cleared");
                updateInfo();
            }
        }));
        compressBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doCompress(); }
        }));
        muteBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doMute(); }
        }));
        extractBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doExtractAudio(); }
        }));
        volumeBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doVolume(); }
        }));
        fadeBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doFade(); }
        }));
        speedBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doSpeed(); }
        }));
        joinBtn.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { doJoin(); }
        }));
    }

    // ------------------------------------------------------------------ the Trim tool

    private Button trimButton(LinearLayout row, String text, String desc, final Runnable action) {
        Button b = makeButton(text, desc, 15);
        b.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { action.run(); }
        }));
        row.addView(b, weight());
        return b;
    }

    private LinearLayout ltrRow(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        row.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(row, matchWrap());
        return row;
    }

    private void buildTrimPanels(LinearLayout outer) {
        trimTop = new LinearLayout(this);
        trimTop.setOrientation(LinearLayout.VERTICAL);
        LinearLayout first = ltrRow(trimTop);
        trimButton(first, "Save", "Save. Confirm and save a new file in the folder Trim", new Runnable() {
            @Override public void run() { saveTrim(); }
        });
        trimButton(first, "Auto Trim", "Auto Trim. Split the whole original file into parts of the time you choose",
                new Runnable() {
                    @Override public void run() { autoTrimBtn.performClick(); }
                });
        LinearLayout marks = ltrRow(trimTop);
        trimButton(marks, "Start Marker", "Start Marker. Set it at the current position", new Runnable() {
            @Override public void run() { if (ready()) setMarker(true, position(), false); }
        });
        trimButton(marks, "End Marker", "End Marker. Set it at the current position", new Runnable() {
            @Override public void run() { if (ready()) setMarker(false, position(), false); }
        });
        trimBottom = new LinearLayout(this);
        trimBottom.setOrientation(LinearLayout.VERTICAL);
        startStep = addMoveRow(true);
        endStep = addMoveRow(false);
        LinearLayout go = ltrRow(trimBottom);
        trimButton(go, "Move to Start", "Move playback to the Start Marker", new Runnable() {
            @Override public void run() { goTo(startMs, "Start Marker"); }
        });
        trimButton(go, "Move to End", "Move playback to the End Marker", new Runnable() {
            @Override public void run() { goTo(endMs, "End Marker"); }
        });
        LinearLayout del = ltrRow(trimBottom);
        trimButton(del, "Delete", "Delete the parts before the Start Marker and after the End Marker", new Runnable() {
            @Override public void run() { cut(false); }
        });
        trimButton(del, "Center Delete", "Center Delete. Delete the part between the markers and join the rest",
                new Runnable() {
                    @Override public void run() { cut(true); }
                });
        trimOuter = outer;
        placeTrimPanels();
    }

    /** Tall screen: panels stay at the top and bottom. Low screen (landscape): they scroll, so nothing is hidden. */
    private void placeTrimPanels() {
        for (View v : new View[]{trimTop, trimBottom}) {
            if (v.getParent() != null) ((android.view.ViewGroup) v.getParent()).removeView(v);
        }
        if (getResources().getConfiguration().screenHeightDp < 600) {
            rootBox.addView(trimTop, rootBox.indexOfChild(toolHelp) + 1, matchWrap());
            rootBox.addView(trimBottom, rootBox.indexOfChild(trimSliders) + 1, matchWrap());
        } else {
            trimOuter.addView(trimTop, 0, matchWrap());
            trimOuter.addView(trimBottom, matchWrap());
        }
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if (trimTop != null) placeTrimPanels();
    }

    private Picker addMoveRow(final boolean isStart) {
        final String n = isStart ? "Start Marker" : "End Marker";
        trimBottom.addView(makeLabel(n));
        LinearLayout row = ltrRow(trimBottom);
        final Button left = trimButton(row, "Move Left", "", new Runnable() {
            @Override public void run() { stepMarker(isStart, -1); }
        });
        final Button right = makeButton("Move Right", "", 15);
        final Picker[] p = new Picker[1];
        Runnable changed = new Runnable() {
            @Override public void run() {
                if (p[0] == null) return;
                left.setContentDescription("Move " + n + " left by " + p[0].describe());
                right.setContentDescription("Move " + n + " right by " + p[0].describe());
            }
        };
        p[0] = new Picker(row, n, 1, 1, changed);   // 1 second
        right.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { stepMarker(isStart, 1); }
        }));
        row.addView(right, weight());
        changed.run();
        return p[0];
    }

    /** which: 0 = playback, 1 = Start Marker, 2 = End Marker. */
    private SeekBar addSlider(final String label, final int which) {
        trimSliders.addView(makeLabel(label));
        SeekBar bar = new SeekBar(this);
        bar.setMinimumHeight(dp(48));
        bar.setContentDescription(label);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int value, boolean fromUser) {
                if (!fromUser || timeline == null) return;
                if (which == 0) {
                    previewEnd = -1;
                    seekClamped(timeline.toSource(value));
                    updateInfo();
                } else {
                    setMarker(which == 1, value, true);
                }
            }

            @Override public void onStartTrackingTouch(SeekBar b) {
            }

            @Override public void onStopTrackingTouch(SeekBar b) {
            }
        });
        trimSliders.addView(bar, matchWrap());
        return bar;
    }

    /** True when the length is known and the temporary timeline exists. */
    private boolean ready() {
        if (player == null || exporting) return false;
        if (timeline == null && duration() != UNKNOWN) {
            timeline = new TrimTimeline(duration());
            startMs = 0;
            endMs = timeline.length();
            syncSliders();
        }
        if (timeline == null) {
            DetailLog.toast(DetailLog.EDIT, this, "The length is not known yet. Please wait.", Toast.LENGTH_SHORT).show();
        }
        return timeline != null;
    }

    /** The playback position: in Trim it is the time in the edited result. */
    private long position() {
        long t = player.getTimeMs();
        return tool == TRIM && timeline != null ? timeline.toEdited(t) : t;
    }

    private void followTimeline() {
        if (player == null) return;
        if (timeline == null) {
            if (duration() != UNKNOWN) ready();
            return;
        }
        if (player.isPlaying()) {
            long to = timeline.jumpFrom(player.getTimeMs());
            if (to >= 0) {
                long now = android.os.SystemClock.uptimeMillis();
                if (to != lastJumpTo || now - lastJumpAt > 1000) {   // never repeat one jump in a loop
                    lastJumpTo = to;
                    lastJumpAt = now;
                    player.seekTo(to);
                }
            } else if (to == -2 && !timeline.unchanged(duration())) {
                player.pause();
            }
        }
        syncSliders();
    }

    private void syncSliders() {
        if (timeline == null) return;
        int max = (int) timeline.length();
        // while playing, move once a second so the screen reader is not flooded
        if (!player.isPlaying() || Math.abs(position() - posBar.getProgress()) >= 1000 || posBar.getMax() != max) {
            setBar(posBar, "Playback position", max, position());
        }
        setBar(startBar, "Start Marker", max, startMs);
        setBar(endBar, "End Marker", max, endMs);
    }

    private void setBar(SeekBar bar, String label, int max, long value) {
        if (bar.getMax() != max) bar.setMax(max);
        // the screen reader says the time, not a percentage
        if (android.os.Build.VERSION.SDK_INT >= 30) bar.setStateDescription(fmt(value));
        if (bar.getProgress() == (int) value && bar.getTag() != null) return;
        bar.setTag(label);
        bar.setProgress((int) value);
        bar.setContentDescription(label + ", " + fmt(value));
    }

    /** The Start Marker is always before the End Marker. */
    private void setMarker(boolean isStart, long value, boolean fromSlider) {
        long len = timeline.length();
        if (isStart) startMs = Math.max(0, Math.min(value, endMs - 1));
        else endMs = Math.min(len, Math.max(value, startMs + 1));
        long now = isStart ? startMs : endMs;
        previewEnd = -1;
        seekClamped(timeline.toSource(now));
        SeekBar bar = isStart ? startBar : endBar;
        bar.setTag(null);
        setBar(bar, isStart ? "Start Marker" : "End Marker", (int) len, now);
        if (!fromSlider) announce((isStart ? "Start" : "End") + " marker at " + fmt(now));
        updateInfo();
    }

    private void stepMarker(boolean isStart, int dir) {
        if (!ready()) return;
        Picker p = isStart ? startStep : endStep;
        long old = isStart ? startMs : endMs;
        setMarker(isStart, StepTime.move(old, p.ms(), dir, 0, timeline.length()), false);
        if ((isStart ? startMs : endMs) == old) {
            announce((isStart ? "Start" : "End") + " marker cannot move further, it stays at " + fmt(old));
        }
    }

    private void goTo(long marker, String name) {
        if (!ready()) return;
        previewEnd = -1;
        player.pause();
        seekClamped(timeline.toSource(marker));
        syncSliders();
        announce("Playback at the " + name + ", " + fmt(marker));
        updateInfo();
    }

    /** Delete and Center Delete change only the temporary timeline; nothing is written before Save. */
    private void cut(boolean centre) {
        if (!ready()) return;
        if (!centre && startMs == 0 && endMs == timeline.length()) {
            announce("Move the Start Marker or the End Marker first");
            return;
        }
        if (centre && startMs <= 0 && endMs >= timeline.length()) {
            announce("The markers cover the whole file. Move the Start Marker or the End Marker inward first");
            return;
        }
        player.pause();
        previewEnd = -1;
        long joint = startMs;
        long before = timeline.length();
        if (!(centre ? timeline.remove(startMs, endMs) : timeline.keep(startMs, endMs))) {
            announce("Nothing would be left after deleting");
            return;
        }
        startMs = 0;
        endMs = timeline.length();
        seekClamped(timeline.toSource(centre ? joint : 0));
        posBar.setTag(null);
        startBar.setTag(null);
        endBar.setTag(null);
        syncSliders();
        announce("Deleted " + fmt(before - endMs) + ". New length " + fmt(endMs) + ". Not saved yet");
        updateInfo();
    }

    private void saveTrim() {
        if (!checkReady() || !ready()) return;
        if (timeline.unchanged(duration()) && startMs == 0 && endMs == timeline.length()) {
            announce("Nothing was changed yet");
            return;
        }
        MediaTranscoder.Job job = newJob();
        List<long[]> parts = timeline.range(startMs, endMs);
        long end = duration();
        for (long[] part : parts) {
            if (part[1] >= end) part[1] = Long.MAX_VALUE;   // to the real end, even if the length was estimated
            job.clips.add(clip(uri, part[0], part[1] == Long.MAX_VALUE ? -1 : part[1]));
        }
        if (job.clips.isEmpty()) {
            announce("Nothing would be saved");
            return;
        }
        trimExpectedMs = endMs - startMs;
        job.exactSound = true;
        job.audioRate = 48000;
        if (isVideoFile()) job.fixedLengthUs = trimExpectedMs * 1000L;
        chooseTrimFormat(job, parts);
    }

    private void addMarkerSettings(LinearLayout root, final Group g, final boolean isStart) {
        String n = g.name + " Marker";

        LinearLayout nudge = new LinearLayout(this);
        nudge.setOrientation(LinearLayout.HORIZONTAL);
        Button back = makeButton(n + " Back", "Move the " + n + " backward by the selected time", 16);
        Button fwd = makeButton(n + " Forward", "Move the " + n + " forward by the selected time", 16);
        nudge.addView(back, weight());
        nudge.addView(fwd, weight());
        root.addView(nudge, matchWrap());
        back.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeMarker(isStart, -1); }
        }));
        fwd.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { nudgeMarker(isStart, 1); }
        }));

        root.addView(makeLabel(n + " step: choose the unit, then the amount"));
        LinearLayout pick = new LinearLayout(this);
        pick.setOrientation(LinearLayout.VERTICAL);
        root.addView(pick, matchWrap());
        g.picker = new Picker(pick, n, 2, 100, null);   // 100 milliseconds, as before
    }

    // ------------------------------------------------------------------ player

    private void startPlayer() {
        try {
            player = new FmPlayer(this);
            player.setListener(new FmPlayer.Listener() {
                @Override public void onPrepared(long lengthMs) {
                    boolean v = player != null && player.hasVideo();
                    hasVideo = v;
                    isVideoKnown = true;
                    videoView.setVisibility(v ? View.VISIBLE : View.GONE);
                    updateTypeButtons();
                }

                @Override public void onPlayingChanged(boolean playing) {
                    PlayerControls.setPlaying(playBtn, playing);
                }

                @Override public void onEnded() {
                    PlayerControls.setPlaying(playBtn, false);
                }

                @Override public void onError(String message) {
                    Logger.log("Media Studio player error: " + message);
                    DetailLog.toast(DetailLog.EDIT, StudioEditorActivity.this,
                            "Cannot play this file: " + message, Toast.LENGTH_LONG).show();
                }

                @Override public void onMessage(String message) {
                    info.announceForAccessibility(message);   // picture number and time, or why not possible
                    updateInfo();
                }

                @Override public void onVideoSize(int width, int height) {
                    videoView.setVideoSize(width, height);
                }

                @Override public void onSubtitle(String textOrNull) {
                }

                @Override public void onTracksChanged() {
                }
            });
            videoView.setSurfaceListener(new FmVideoLayout.SurfaceListener() {
                @Override public void surfaceReady(Surface s) {
                    if (player != null) player.setSurface(s);
                }

                @Override public void surfaceGone() {
                    if (player != null) player.setSurface(null);
                }
            });
            player.open(uri, 0);
            player.play();
        } catch (Throwable t) {
            Logger.log("Media Studio player init error", t);
            DetailLog.toast(DetailLog.EDIT, this, "Player could not start", Toast.LENGTH_LONG).show();
        }
    }

    private long duration() {
        if (player == null) return UNKNOWN;
        long d = player.getLengthMs();
        return d > 0 ? d : UNKNOWN;
    }

    /** Moves to this time (inside the file) and returns the time that was really used. */
    private long seekClamped(long ms) {
        if (player == null) return 0;
        long dur = duration();
        if (ms < 0) ms = 0;
        if (dur != UNKNOWN && ms > dur) ms = dur;
        player.seekTo(ms);
        return ms;
    }

    private void moveBy(long delta, String what) {
        if (player == null) return;
        previewEnd = -1;
        long to;
        if (tool == TRIM && timeline != null) {
            to = Math.max(0, Math.min(timeline.length(), position() + delta));
            seekClamped(timeline.toSource(to));
        } else {
            to = seekClamped(player.getTimeMs() + delta);
        }
        announce(what + ", position " + fmt(to));
        updateInfo();
    }

    private void customMove(int dir) {
        Group g = useStart.isChecked() ? startG : endG;
        long step = g.step();
        moveBy(dir * step, (dir < 0 ? "Custom back " : "Custom forward ") + g.describe());
    }

    private void nudgeMarker(boolean isStart, int dir) {
        if (player == null) return;
        Group g = isStart ? startG : endG;
        long dur = duration();
        if (dur == UNKNOWN) {
            announce("The length is not known yet. Please wait.");
            return;
        }
        // a marker that is not set yet starts from its own end of the file
        long cur = isStart ? (startMs < 0 ? 0 : startMs) : (endMs < 0 ? dur : endMs);
        long min = !isStart && startMs >= 0 ? Math.min(dur, startMs + 1) : 0;
        long max = isStart && endMs >= 0 ? Math.max(0, endMs - 1) : dur;
        long v = StepTime.move(cur, g.step(), dir, min, max);
        if (isStart) startMs = v; else endMs = v;
        previewEnd = -1;
        seekClamped(v);
        announce(g.name + (v == cur ? " marker cannot move further, it stays at " : " marker moved to ") + fmt(v));
        updateInfo();
    }

    private void doPreview() {
        DetailLog.add(DetailLog.EDIT, "Preview selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (player == null) return;
        long s = startMs >= 0 ? startMs : 0;
        long e = endMs;
        if (e >= 0 && e <= s) {
            DetailLog.toast(DetailLog.EDIT, this, "The End Marker must be after the Start Marker", Toast.LENGTH_LONG).show();
            return;
        }
        seekClamped(tool == TRIM && timeline != null ? timeline.toSource(s) : s);
        previewEnd = e;
        player.play();
        announce("Preview started from " + fmt(s));
    }

    // ------------------------------------------------------------------ text helpers

    private String fmt(long ms) {
        if (ms < 0) ms = 0;
        long h = ms / 3600000L;
        long m = (ms % 3600000L) / 60000L;
        long s = (ms % 60000L) / 1000L;
        long milli = ms % 1000L;
        if (h > 0) return String.format(Locale.US, "%d:%02d:%02d.%03d", h, m, s, milli);
        return String.format(Locale.US, "%d:%02d.%03d", m, s, milli);
    }

    private void announce(String text) {
        DetailLog.add(DetailLog.EDIT, text);
        try {
            info.announceForAccessibility(text);
        } catch (Throwable ignored) {
        }
        DetailLog.toast(DetailLog.EDIT, this, text, Toast.LENGTH_SHORT).show();
    }

    private void announceLong(String text) {
        DetailLog.add(DetailLog.EDIT, text);
        new AlertDialog.Builder(this).setTitle("Could not save").setMessage(text)
                .setPositiveButton("Close", null).show();
    }

    private void updateInfo() {
        if (player == null || info == null) return;
        long dur = tool == TRIM && timeline != null ? timeline.length() : duration();
        String d = (dur == UNKNOWN) ? "unknown" : fmt(dur);
        if (sizeText == null) {
            long bytes = sourceSize();
            sizeText = bytes > 0 ? " File size: " + Util.humanSize(bytes) + "." : "";
        }
        String s = "Position " + fmt(position()) + " of " + d
                + ". Start marker: " + (startMs >= 0 ? fmt(startMs) : "not set")
                + ". End marker: " + (endMs >= 0 ? fmt(endMs) : "not set") + "." + sizeText;
        if (!s.equals(lastInfo)) {
            lastInfo = s;
            info.setText(s);
        }
    }

    private String displayName(Uri u) {
        try {
            if ("content".equals(u.getScheme())) {
                Cursor c = getContentResolver().query(u, null, null, null, null);
                if (c != null) {
                    try {
                        int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                        if (idx >= 0 && c.moveToFirst()) {
                            String n = c.getString(idx);
                            if (n != null) return n;
                        }
                    } finally {
                        c.close();
                    }
                }
            }
            String last = u.getLastPathSegment();
            if (last != null) return last;
        } catch (Throwable ignored) {
        }
        return "media";
    }

    private boolean isVideoFile() {
        if (isVideoKnown) return hasVideo;
        return Util.VIDEO.contains(Util.ext(fileName));
    }

    // ------------------------------------------------------------------ editing operations

    /** A part of this file in the new editor: times in milliseconds, to < 0 means to the end. */
    private MediaTranscoder.Clip clip(Uri u, long fromMs, long toMs) {
        return new MediaTranscoder.Clip(u, fromMs > 0 ? fromMs * 1000L : 0, toMs >= 0 ? toMs * 1000L : -1);
    }

    /** A new job for this file: the picture is used when the file is a video. */
    private MediaTranscoder.Job newJob() {
        MediaTranscoder.Job j = new MediaTranscoder.Job();
        j.video = isVideoFile();
        j.audio = true;
        return j;
    }

    private boolean checkReady() {
        if (player == null) return false;
        if (exporting) {
            DetailLog.toast(DetailLog.EDIT, this, "Please wait, another edit is running", Toast.LENGTH_LONG).show();
            return false;
        }
        return true;
    }

    private void doTrim() {
        DetailLog.add(DetailLog.EDIT, "Trim selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        if (startMs < 0 && endMs < 0) {
            DetailLog.toast(DetailLog.EDIT, this, "Set the Start Marker and/or the End Marker first", Toast.LENGTH_LONG).show();
            return;
        }
        long s = startMs >= 0 ? startMs : 0;
        long e = endMs;
        if (e >= 0 && e <= s) {
            DetailLog.toast(DetailLog.EDIT, this, "The End Marker must be after the Start Marker", Toast.LENGTH_LONG).show();
            return;
        }
        MediaTranscoder.Job job = newJob();
        job.clips.add(clip(uri, s, e));
        askNameAndTranscode("_trimmed", job);
    }

    private void doDeleteBetween() {
        DetailLog.add(DetailLog.EDIT, "Delete between markers selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        if (startMs < 0 || endMs < 0) {
            DetailLog.toast(DetailLog.EDIT, this, "Set both the Start Marker and the End Marker first", Toast.LENGTH_LONG).show();
            return;
        }
        if (endMs <= startMs) {
            DetailLog.toast(DetailLog.EDIT, this, "The End Marker must be after the Start Marker", Toast.LENGTH_LONG).show();
            return;
        }
        long dur = duration();
        MediaTranscoder.Job job = newJob();
        if (startMs > 0) {
            job.clips.add(clip(uri, 0, startMs));
        }
        if (dur == UNKNOWN || endMs < dur) {
            job.clips.add(clip(uri, endMs, -1));
        }
        if (job.clips.isEmpty()) {
            DetailLog.toast(DetailLog.EDIT, this, "Nothing would be left after deleting", Toast.LENGTH_LONG).show();
            return;
        }
        if (dur != UNKNOWN) {   // the same exact length and no added silence as in Trim
            trimExpectedMs = startMs + Math.max(0, dur - endMs);
            job.exactSound = true;
            job.audioRate = 48000;
        }
        askNameAndTranscode("_cut", job);
    }

    private void doMute() {
        DetailLog.add(DetailLog.EDIT, "Mute video selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        if (!isVideoFile()) {
            DetailLog.toast(DetailLog.EDIT, this, "Mute is only for video", Toast.LENGTH_LONG).show();
            return;
        }
        MediaTranscoder.Job job = newJob();
        if (!addMarkedClip(job)) return;
        job.audio = false;       // the sound is left out
        job.copyVideo = true;    // the picture is copied as it is when the file type allows it
        askNameAndTranscode("_muted", job);
    }

    /** Adds the part between the markers (or the whole file). False when the markers are the wrong way round. */
    private boolean addMarkedClip(MediaTranscoder.Job job) {
        long s = startMs >= 0 ? startMs : 0;
        if (endMs >= 0 && endMs <= s) {
            DetailLog.toast(DetailLog.EDIT, this, "The End Marker must be after the Start Marker", Toast.LENGTH_LONG).show();
            return false;
        }
        job.clips.add(clip(uri, s, endMs));
        return true;
    }

    // ------------------------------------------------------------------ the picture

    private void stepPicture(int dir) {
        if (player == null || !player.hasVideo()) return;
        previewEnd = -1;
        final TrimTimeline edits = tool == TRIM ? timeline : null;
        player.setFrameFilter(edits == null ? null : new FmPlayer.FrameFilter() {
            @Override public boolean kept(long us) {
                return edits.keptUs(us);
            }
        });
        player.stepFrame(dir);
    }

    private Spinner choice(LinearLayout box, String label, String[] values) {
        TextView name = makeLabel(label);
        box.addView(name);
        Spinner sp = new Spinner(this);
        sp.setPrompt(label);
        sp.setId(View.generateViewId());
        name.setLabelFor(sp.getId());
        ArrayAdapter<String> a = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, values);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(a);
        box.addView(sp, matchWrap());
        return sp;
    }

    private void doPicture() {
        DetailLog.add(DetailLog.EDIT, "Picture settings selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        final int[] turns = {0, 90, 270, 180};
        final float[] aspects = {0f, 1f, 9f / 16f, 16f / 9f, 4f / 5f, 4f / 3f};
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        TextView note = new TextView(this);
        note.setText(markersNote() + " The video is saved again, so it takes some time.");
        box.addView(note);
        final Spinner turn = choice(box, "Turn", new String[]{"Do not turn", "Turn right (90 degrees)",
                "Turn left (90 degrees)", "Upside down (180 degrees)"});
        final Spinner mirror = choice(box, "Mirror", new String[]{"Do not mirror", "Mirror left to right",
                "Flip top to bottom"});
        final Spinner shape = choice(box, "Picture shape (the middle is kept, the edges are cut off)",
                new String[]{"Keep the shape", "Square 1 to 1", "Tall 9 to 16", "Wide 16 to 9", "Portrait 4 to 5",
                        "Classic 4 to 3"});
        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Change the picture")
                .setView(sv)
                .setPositiveButton("Continue", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        MediaTranscoder.Job job = newJob();
                        job.turn = turns[turn.getSelectedItemPosition()];
                        job.mirrorH = mirror.getSelectedItemPosition() == 1;
                        job.mirrorV = mirror.getSelectedItemPosition() == 2;
                        job.aspect = aspects[shape.getSelectedItemPosition()];
                        if (job.turn == 0 && !job.mirrorH && !job.mirrorV && job.aspect == 0f) {
                            announce("Nothing was chosen");
                            return;
                        }
                        if (!addMarkedClip(job)) return;
                        askNameAndTranscode("_picture", job);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Saves the picture at the current position, in the full size of the video. */
    private void doGrab() {
        DetailLog.add(DetailLog.EDIT, "Save picture from video selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (player == null) return;
        player.pause();
        final long atMs = player.getTimeMs();
        final String base = baseName();
        announce("Saving the picture");
        new Thread(new Runnable() {
            @Override public void run() {
                MediaMetadataRetriever r = new MediaMetadataRetriever();
                File out = null;
                String msg;
                try {
                    r.setDataSource(StudioEditorActivity.this, uri);
                    Bitmap b = r.getFrameAtTime(atMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST);
                    if (b == null) throw new IllegalStateException("no picture at " + atMs);
                    File dir = new File(Util.internalRoot(), "Media Studio");
                    if (!dir.exists()) dir.mkdirs();
                    out = Util.uniqueFile(dir, base + "_" + atMs + "ms.png");
                    FileOutputStream fo = new FileOutputStream(out);
                    try {
                        if (!b.compress(Bitmap.CompressFormat.PNG, 100, fo)) {
                            throw new IOException("The image could not be written");
                        }
                    } finally {
                        fo.close();
                        b.recycle();
                    }
                    MediaScannerConnection.scanFile(StudioEditorActivity.this,
                            new String[]{out.getAbsolutePath()}, null, null);
                    Util.changeStamp = System.currentTimeMillis();
                    msg = "Picture saved: " + out.getName() + " in the folder Media Studio";
                } catch (Throwable t) {
                    Logger.log("Media Studio save picture error", t);
                    DetailLog.failed(DetailLog.EDIT, "Save picture from video", 0, String.valueOf(t));
                    if (out != null) out.delete();
                    msg = "The picture could not be saved";
                } finally {
                    try {
                        r.release();
                    } catch (Throwable ignored) {
                        // nothing to do
                    }
                }
                final String m = msg;
                final boolean saved = out != null && out.exists();
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (!saved || isFinishing()) {
                            announce(m);   // stay in the tool, so that it can be tried again
                            return;
                        }
                        new AlertDialog.Builder(StudioEditorActivity.this)
                                .setTitle("Done")
                                .setMessage(m)
                                .setPositiveButton("Done, back to the tools", null)
                                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                                    @Override public void onDismiss(DialogInterface d) {
                                        toolFinished();
                                    }
                                })
                                .show();
                    }
                });
            }
        }).start();
    }

    // ------------------------------------------------------------------ more editing: volume, fades, speed, join, extract

    /** Buttons that make sense for the kind of file: audio files and video files get different ones. */
    private void updateTypeButtons() {
        boolean video = isVideoFile();
        muteBtn.setVisibility(video ? View.VISIBLE : View.GONE);
        extractBtn.setVisibility(video ? View.VISIBLE : View.GONE);
        volumeBtn.setVisibility(View.VISIBLE);
        fadeBtn.setVisibility(View.VISIBLE);
        speedBtn.setVisibility(View.VISIBLE);
        pictureBtn.setVisibility(video ? View.VISIBLE : View.GONE);
        grabBtn.setVisibility(video ? View.VISIBLE : View.GONE);
        frameRow.setVisibility(video ? View.VISIBLE : View.GONE);
        joinBtn.setVisibility(View.VISIBLE);
        joinBtn.setText(video ? "Join with other videos" : "Join with other audio files");
        joinBtn.setContentDescription(joinBtn.getText());
        showTool();
    }

    private static void show(View v, boolean visible) {
        v.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** The same list of tools for video and audio; some tools exist for video only. */
    private static boolean onlyVideo(int t) {
        return t == PICTURE || t == MUTE || t == EXTRACT || t == GRAB;
    }

    /** The words of the video screen, said for an audio file. */
    private String forKind(String text) {
        return isVideoFile() ? text : text.replace("videos", "audio files").replace("video", "audio");
    }

    /** Only the controls of the open tool are shown. */
    private void showTool() {
        boolean video = isVideoFile();
        if (!video && onlyVideo(tool)) tool = MENU;   // the file turned out to have no picture
        boolean menu = tool == MENU;
        // making audio smaller always takes the whole file, so no markers are offered there
        boolean markers = !menu && tool != JOIN && tool != GRAB && !(tool == COMPRESS && !video);
        show(backBtn, !menu);
        show(toolHeading, !menu);
        show(toolHelp, !menu);
        toolHeading.setText(forKind(TOOL_NAMES[tool]));
        toolHelp.setText(tool == COMPRESS && !video
                ? "Press the button to make a smaller file. The whole audio is used." : forKind(TOOL_HELP[tool]));
        show(menuBox, menu);
        ((TextView) menuBox.getChildAt(0)).setText(video ? "Video editing tools" : "Audio editing tools");
        for (int i = TRIM; i <= GRAB; i++) {
            Button b = (Button) menuBox.getChildAt(i);
            b.setText(forKind(TOOL_NAMES[i]));
            b.setContentDescription(b.getText());
            show(b, video || !onlyVideo(i));
        }
        show(rewBtn, !menu && tool != JOIN);
        show(fwdBtn, !menu && tool != JOIN);
        show(frameRow, video && !menu && tool != JOIN);
        show(fineBtn, markers && tool != TRIM);
        fineBtn.setText(fineOpen ? "Hide fine marker settings" : "Fine marker settings");
        fineBtn.setContentDescription(fineBtn.getText());
        show(customRow, markers && fineOpen);
        show(customLabel, markers && fineOpen);
        show(customChoice, markers && fineOpen);
        show(markerBox, markers && fineOpen);
        show(bottomBar, markers && tool != TRIM);
        show(trimTop, tool == TRIM);
        show(trimBottom, tool == TRIM);
        show(trimSliders, tool == TRIM);
        show(delBtn, tool == CUT);
        show(editHeading, false);
        show(trimBtn, false);   // replaced by Save at the top
        show(autoTrimBtn, tool == CUT);
        show(previewBtn, markers);
        show(clearBtn, markers);
        show(compressBtn, tool == COMPRESS);
        show(muteBtn, tool == MUTE);
        show(extractBtn, tool == EXTRACT);
        show(volumeBtn, tool == VOLUME);
        show(fadeBtn, tool == FADE);
        show(speedBtn, tool == SPEED);
        show(pictureBtn, tool == PICTURE);
        show(grabBtn, tool == GRAB);
        show(joinBtn, tool == JOIN);
    }

    /** After the work of a tool is finished: back to the list of tools, with fresh markers next time. */
    private void toolFinished() {
        if (isFinishing()) return;
        markerTool = MENU;
        openTool(MENU);
    }

    private void openTool(int which) {
        if (player != null) player.pause();
        previewEnd = -1;
        // markers belong to one tool, so that they never cut a file in another tool by surprise
        if (which != MENU && which != markerTool) {
            startMs = -1;
            endMs = -1;
            markerTool = which;
        }
        tool = which;
        timeline = null;   // leaving a tool throws away its temporary edits
        if (player != null) player.setExactSeek(which == TRIM);
        if (which == TRIM) {
            startMs = -1;
            endMs = -1;
        }
        fineOpen = false;
        showTool();
        updateInfo();
        scroller.scrollTo(0, 0);
        final View first = which == MENU ? menuBox.getChildAt(0) : toolHeading;
        first.postDelayed(new Runnable() {
            @Override public void run() {
                // take the screen reader to the top of the new screen
                first.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED);
            }
        }, 200);
    }

    /** Back: from a tool to the list of tools first. */
    @Override
    public void onBackPressed() {
        if (menuBox != null && tool != MENU) {
            openTool(MENU);
            return;
        }
        super.onBackPressed();
    }

    /** The part between the markers (or the whole file when there are no markers). */
    private AudioShrinker.Options rangeOptions() {
        AudioShrinker.Options o = new AudioShrinker.Options();
        if (startMs > 0) o.startUs = startMs * 1000L;
        if (endMs >= 0) o.endUs = endMs * 1000L;
        long d = duration();
        if (d != UNKNOWN && d > 0) o.totalUs = d * 1000L;
        return o;
    }

    private String markersNote() {
        String n = (startMs >= 0 || endMs >= 0)
                ? "Only the part between the markers is saved." : "The whole file is saved.";
        if (isVideoFile() && (startMs >= 0 || endMs >= 0)) {
            n += " In a video the cut starts at the nearest earlier key picture, so it can begin a moment before the marker.";
        }
        return n;
    }

    /** Video: the sound is changed and the picture is copied as it is (fast, no loss of quality). */
    private void saveVideoWithSoundEffects(String suffix, final AudioShrinker.Options o) {
        askNameAndRun(suffix, ".mp4", new OutStarter() {
            @Override public void start(File out) {
                // only the sound changes, so the new video is about as big as the old one
                long size = sourceSize();
                File dir = out.getParentFile();
                long free = dir != null ? dir.getUsableSpace() : 0;
                if (free > 0 && size > free) {
                    announceLong("Not enough free space. " + Util.humanSize(size) + " is needed and "
                            + Util.humanSize(free) + " is free.");
                    return;
                }
                runAudioShrink(out, 48000, 128000, false, false, o, true, new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(StudioEditorActivity.this)
                                .setTitle("Could not create the video")
                                .setMessage("Either this video has no sound, or its format cannot be saved this way on this "
                                        + "phone (some formats, like WebM or MKV). "
                                        + "Details are in the log file in the Documents folder.")
                                .setPositiveButton("Close", null)
                                .show();
                    }
                });
            }
        });
    }

    private void saveSoundEffects(String suffix, AudioShrinker.Options o) {
        if (isVideoFile()) saveVideoWithSoundEffects(suffix, o);
        else saveAudioWithEffects(suffix, o);
    }

    private void saveAudioWithEffects(String suffix, final AudioShrinker.Options o) {
        askNameAndRun(suffix, ".m4a", new OutStarter() {
            @Override public void start(File out) {
                runAudioShrink(out, 48000, 128000, false, false, o, new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(StudioEditorActivity.this)
                                .setTitle("Could not create the file")
                                .setMessage("This edit could not be done on this phone. Details are in the log file "
                                        + "in the Documents folder.")
                                .setPositiveButton("Close", null)
                                .show();
                    }
                });
            }
        });
    }

    private void doVolume() {
        DetailLog.add(DetailLog.EDIT, "Volume selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        final String[] labels = {"Much quieter (25 percent)", "Quieter (50 percent)", "A little quieter (75 percent)",
                "A little louder (125 percent)", "Louder (150 percent)", "Much louder (200 percent)",
                "Very loud (300 percent)"};
        final float[] gains = {0.25f, 0.5f, 0.75f, 1.25f, 1.5f, 2f, 3f};
        new AlertDialog.Builder(this)
                .setTitle("Volume")
                .setMessage(markersNote() + " Loud sound is limited softly so it does not break up.")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        AudioShrinker.Options o = rangeOptions();
                        o.gain = gains[which];
                        saveSoundEffects("_volume", o);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void doFade() {
        DetailLog.add(DetailLog.EDIT, "Fade selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        final String[] labels = {"Fade in, 1 second", "Fade in, 3 seconds", "Fade out, 1 second", "Fade out, 3 seconds",
                "Fade in and fade out, 2 seconds", "Fade in and fade out, 5 seconds"};
        final long[] fin = {1000, 3000, 0, 0, 2000, 5000};
        final long[] fout = {0, 0, 1000, 3000, 2000, 5000};
        new AlertDialog.Builder(this)
                .setTitle("Fade")
                .setMessage(markersNote())
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        AudioShrinker.Options o = rangeOptions();
                        long length = (o.endUs >= 0 ? o.endUs : o.totalUs) - Math.max(0, o.startUs);
                        if (fout[which] > 0 && length <= 0) {
                            DetailLog.toast(DetailLog.EDIT, StudioEditorActivity.this,
                                    "The length of this file is not known yet. Wait a moment and try again.",
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        o.fadeInUs = fin[which] * 1000L;
                        o.fadeOutUs = fout[which] * 1000L;
                        saveSoundEffects("_fade", o);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void doExtractAudio() {
        DetailLog.add(DetailLog.EDIT, "Extract audio selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        final String[] labels = {"Extract the sound as it is", "Extract and make it louder (150 percent)",
                "Extract and make it much louder (250 percent)"};
        final float[] gains = {1f, 1.5f, 2.5f};
        new AlertDialog.Builder(this)
                .setTitle("Extract the sound")
                .setMessage("The sound of the video is saved as an audio file (.m4a). " + markersNote())
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        AudioShrinker.Options o = rangeOptions();
                        o.gain = gains[which];
                        saveAudioWithEffects("_audio", o);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void doSpeed() {
        DetailLog.add(DetailLog.EDIT, "Speed selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        final String[] labels = {"Quarter speed (0.25x)", "Half speed (0.5x)", "Slower (0.75x)",
                "A little faster (1.25x)", "Faster (1.5x)", "Double speed (2x)", "Three times (3x)", "Four times (4x)"};
        final float[] speeds = {0.25f, 0.5f, 0.75f, 1.25f, 1.5f, 2f, 3f, 4f};
        new AlertDialog.Builder(this)
                .setTitle("Change speed")
                .setMessage("The voice keeps its pitch. " + markersNote()
                        + (isVideoFile() ? " The video is saved again, so it takes longer." : ""))
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        MediaTranscoder.Job job = newJob();
                        job.speed = speeds[which];   // the pictures and the sound change together, the voice keeps its pitch
                        if (!addMarkedClip(job)) return;
                        askNameAndTranscode("_speed", job);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static final int REQ_JOIN = 5501;

    private void doJoin() {
        DetailLog.add(DetailLog.EDIT, "Join selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        Intent i = new Intent(this, StudioListActivity.class);
        i.putExtra("type", isVideoFile() ? "video" : "audio");
        i.putExtra(StudioListActivity.EXTRA_PICK, true);
        startActivityForResult(i, REQ_JOIN);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_JOIN || resultCode != RESULT_OK || data == null) return;
        final List<Uri> picked = new ArrayList<Uri>();
        ArrayList<String> paths = data.getStringArrayListExtra(StudioListActivity.EXTRA_PATHS);
        if (paths != null) {
            for (String p : paths) picked.add(Uri.fromFile(new File(p)));
        }
        if (picked.isEmpty()) return;
        StringBuilder sb = new StringBuilder("The files will be joined in this order:\n1. " + fileName);
        for (int i = 0; i < picked.size(); i++) sb.append("\n").append(i + 2).append(". ").append(displayName(picked.get(i)));
        final boolean video = isVideoFile();
        if (video) sb.append("\n\nThe new video has the picture size of the first one. A video of another shape gets "
                + "black borders.");
        new AlertDialog.Builder(this)
                .setTitle("Join " + (picked.size() + 1) + (video ? " videos" : " audio files"))
                .setMessage(sb.toString())
                .setPositiveButton("Join", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        MediaTranscoder.Job job = new MediaTranscoder.Job();
                        job.video = video;
                        job.audio = true;
                        job.clips.add(clip(uri, 0, -1));
                        for (Uri u : picked) job.clips.add(clip(u, 0, -1));
                        askNameAndTranscode("_joined", job);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void doCompress() {
        DetailLog.add(DetailLog.EDIT, "Compress selected" + " (start marker ms: " + startMs + ", end marker ms: " + endMs + ", -1 means not set)");
        if (!checkReady()) return;
        if (isVideoFile()) compressVideo(); else compressAudio();
    }

    private void compressAudio() {
        final String[] labels = {
                "Voice, very small (16 kHz, 24 kbps, mono)",
                "Smallest (22 kHz, 40 kbps)",
                "Small (32 kHz, 64 kbps)",
                "Voice message (.ogg, Opus): smallest (12 kHz, 12 kbps, mono)",
                "Voice message (.ogg, Opus): standard (16 kHz, 16 kbps, mono)",
                "Voice message (.ogg, Opus): better quality (24 kHz, 32 kbps, mono)"};
        final int[] rates = {16000, 22050, 32000, 12000, 16000, 24000};
        final int[] bitrates = {24000, 40000, 64000, 12000, 16000, 32000};
        new AlertDialog.Builder(this)
                .setTitle("Reduce audio size")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        final int idx = which;
                        if (idx >= 3) {
                            compressAudioVoice(rates[idx], bitrates[idx]);
                            return;
                        }
                        askNameAndRun("_small", new OutStarter() {
                            @Override public void start(final File out) {
                                runAudioShrink(out, rates[idx], bitrates[idx], idx == 0, false, new Runnable() {
                                    @Override public void run() {
                                        fallbackAudioShrink(rates[idx], bitrates[idx], out);
                                    }
                                });
                            }
                        });
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Voice message: Opus audio in an OGG container, saved with the extension .ogg. */
    private void compressAudioVoice(final int rate, final int bitrate) {
        if (!AudioShrinker.opusSupported()) {
            new AlertDialog.Builder(this)
                    .setTitle("Not available on this phone")
                    .setMessage("The voice message format (Opus audio in an OGG file) needs Android 10 or newer "
                            + "with a built-in Opus encoder. This phone (Android "
                            + android.os.Build.VERSION.RELEASE + ") cannot create it. "
                            + "The other options in this list still work.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        askNameAndRun("_voice", ".ogg", new OutStarter() {
            @Override public void start(final File out) {
                runAudioShrink(out, rate, bitrate, true, true, new Runnable() {
                    @Override public void run() {
                        new AlertDialog.Builder(StudioEditorActivity.this)
                                .setTitle("Could not create the file")
                                .setMessage("The voice message file (.ogg, Opus) could not be created from this "
                                        + "audio on this phone. Details are in the log file in the Documents folder.")
                                .setPositiveButton("Close", null)
                                .show();
                    }
                });
            }
        });
    }

    /** Second way (our own editor engine) when the first way cannot run on this phone. */
    private void fallbackAudioShrink(int rate, int bitrate, File out) {
        MediaTranscoder.Job job = new MediaTranscoder.Job();
        job.video = false;
        job.audio = true;
        job.audioRate = rate;
        job.audioBitrate = bitrate;
        job.clips.add(clip(uri, 0, -1));
        runTranscode(job, out);
    }

    private AtomicBoolean shrinkCancel;

    private void runAudioShrink(final File out, final int rate, final int bitrate,
                                final boolean mono, final boolean opus, final Runnable fallback) {
        runAudioShrink(out, rate, bitrate, mono, opus, null, fallback);
    }

    private void runAudioShrink(final File out, final int rate, final int bitrate,
                                final boolean mono, final boolean opus, final AudioShrinker.Options opts,
                                final Runnable fallback) {
        runAudioShrink(out, rate, bitrate, mono, opus, opts, false, fallback);
    }

    /** videoMode: the sound is changed and put under the original picture, which is copied as it is. */
    private void runAudioShrink(final File out, final int rate, final int bitrate,
                                final boolean mono, final boolean opus, final AudioShrinker.Options opts,
                                final boolean videoMode, final Runnable fallback) {
        if (player != null) player.pause();
        previewEnd = -1;
        exporting = true;
        final long srcSize = sourceSize();
        final AtomicBoolean cancel = new AtomicBoolean(false);
        shrinkCancel = cancel;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);   // the screen stays on while saving
        Logger.log("Media Studio audio shrink start: " + out.getAbsolutePath()
                + " rate=" + rate + " bitrate=" + bitrate + (opus ? " (Opus in OGG)" : " (AAC)"));

        progressDlg = new AlertDialog.Builder(this)
                .setTitle("Please wait")
                .setMessage("Processing, 0 percent done")
                .setCancelable(false)
                .setNegativeButton("Cancel", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancel.set(true);
                        finishExport();
                        DetailLog.toast(DetailLog.EDIT, StudioEditorActivity.this, "Cancelled", Toast.LENGTH_SHORT).show();
                    }
                }))
                .create();
        progressDlg.show();

        new Thread(new Runnable() {
            @Override public void run() {
                final long began = DetailLog.begin(DetailLog.EDIT, "Audio export " + out.getName()
                        + " (sample rate " + rate + ", bit rate " + bitrate + ", mono " + mono + ")");
                Throwable err = null;
                try {
                    AudioShrinker.Progress prog = new AudioShrinker.Progress() {
                        @Override public void onProgress(final int p) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    if (progressDlg != null && !cancel.get()) {
                                        progressDlg.setMessage("Processing, " + (videoMode ? p * 6 / 10 : p) + " percent done");
                                    }
                                }
                            });
                        }
                    };
                    if (videoMode && opts != null) {
                        File tmpAudio = new File(getCacheDir(), "studio_audio_" + System.currentTimeMillis() + ".m4a");
                        try {
                            long aligned = VideoRemux.keyFrameBefore(StudioEditorActivity.this, uri, opts.startUs);
                            AudioShrinker.Options o2 = new AudioShrinker.Options();
                            o2.gain = opts.gain;
                            o2.fadeInUs = opts.fadeInUs;
                            o2.fadeOutUs = opts.fadeOutUs;
                            o2.endUs = opts.endUs;
                            o2.totalUs = opts.totalUs;
                            o2.startUs = aligned > 0 ? aligned : -1;   // the sound starts with the key picture
                            AudioShrinker.process(StudioEditorActivity.this, uri, tmpAudio, rate, bitrate, mono, o2,
                                    cancel, prog);
                            if (!cancel.get()) {
                                VideoRemux.mux(StudioEditorActivity.this, uri, tmpAudio, out, aligned, opts.endUs, cancel,
                                        new VideoRemux.Progress() {
                                            @Override public void onProgress(final int p) {
                                                runOnUiThread(new Runnable() {
                                                    @Override public void run() {
                                                        if (progressDlg != null && !cancel.get()) {
                                                            progressDlg.setMessage("Processing, " + (60 + p * 4 / 10)
                                                                    + " percent done");
                                                        }
                                                    }
                                                });
                                            }
                                        });
                            }
                        } finally {
                            tmpAudio.delete();
                        }
                    } else if (opts != null) {
                        AudioShrinker.process(StudioEditorActivity.this, uri, out, rate, bitrate, mono, opts, cancel, prog);
                    } else if (opus) {
                        AudioShrinker.runOpus(StudioEditorActivity.this, uri, out, rate, bitrate, cancel, prog);
                    } else {
                        AudioShrinker.run(StudioEditorActivity.this, uri, out, rate, bitrate, mono, cancel, prog);
                    }
                } catch (Throwable e) {
                    err = e;
                }
                final Throwable fe = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (cancel.get()) {
                            out.delete();
                            DetailLog.cancelled(DetailLog.EDIT, "Audio export " + out.getName(), began);
                            return;
                        }
                        if (fe == null) {
                            DetailLog.worked(DetailLog.EDIT, "Audio export " + out.getName(), began);
                            finishExport();
                            exportDone(out, srcSize);
                        } else {
                            DetailLog.failed(DetailLog.EDIT, "Audio export " + out.getName(), began, String.valueOf(fe));
                            Logger.log("Media Studio audio shrink failed" + (opus ? "" : ", using the older method"), fe);
                            finishExport();
                            out.delete();
                            fallback.run();
                        }
                    }
                });
            }
        }).start();
    }

    private void compressVideo() {
        final String[] labels = {
                "Smallest (360p, low quality)",
                "Small (480p)",
                "Medium (720p)"};
        final int[] shortSide = {360, 480, 720};
        final int[] bitrates = {600000, 1200000, 2500000};
        new AlertDialog.Builder(this)
                .setTitle((startMs >= 0 || endMs >= 0) ? "Reduce size of the marked part" : "Reduce video size")
                .setItems(labels, Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        // only made smaller, never bigger: the engine keeps a picture that is already small enough
                        MediaTranscoder.Job job = new MediaTranscoder.Job();
                        job.video = true;
                        job.audio = true;
                        job.maxShortSide = shortSide[which];
                        job.videoBitrate = bitrates[which];
                        if (!addMarkedClip(job)) return;
                        askNameAndTranscode("_small", job);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------ saving

    private String baseName() {
        String n = fileName;
        int i = n.lastIndexOf('.');
        if (i > 0) n = n.substring(0, i);
        return n.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    /** Asks for the name of the NEW file, then runs the edit. The original file is never touched. */
    private void askNameAndTranscode(String suffix, final MediaTranscoder.Job job) {
        askNameAndRun(suffix, new OutStarter() {
            @Override public void start(File out) {
                runTranscode(job, out);
            }
        });
    }

    private interface OutStarter {
        void start(File out);
    }

    private void askNameAndRun(String suffix, final OutStarter starter) {
        askNameAndRun(suffix, isVideoFile() ? ".mp4" : ".m4a", starter);
    }

    private void askNameAndRun(String suffix, final String ext, final OutStarter starter) {
        final EditText et = new EditText(this);
        et.setText(baseName() + suffix);
        et.setHint("Name of the new file");
        et.setSelectAllOnFocus(true);
        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("Save as a new file")
                .setMessage("Name of the new file (" + ext + " is added automatically). "
                        + "Your original file stays untouched." + roomNote())
                .setView(et)
                .setPositiveButton("Save", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String name = et.getText().toString().trim().replaceAll("[\\\\/:*?\"<>|]", "_");
                        if (name.length() == 0) name = baseName() + "_edited";
                        File dir = new File(Util.internalRoot(), tool == TRIM ? "Trim" : "Media Studio");
                        if (!dir.exists()) dir.mkdirs();
                        File out = Util.uniqueFile(dir, name + ext);
                        DetailLog.add(DetailLog.EDIT, "New file name chosen: " + out.getName());
                        starter.start(out);
                    }
                }))
                .setNegativeButton("Cancel", null)
                .create();
        dlg.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dlg.show();
    }

    private String roomNote() {
        StringBuilder b = new StringBuilder();
        long size = sourceSize();
        if (size > 0) b.append("\nOriginal file size: ").append(Util.humanSize(size)).append('.');
        long free = Util.internalRoot().getUsableSpace();
        if (free > 0) b.append("\nFree space: ").append(Util.humanSize(free)).append('.');
        return b.toString();
    }

    /** Runs an edit with our own editor engine in the background, with a progress window that can be cancelled. */
    private void runTranscode(final MediaTranscoder.Job job, final File out) {
        DetailLog.add(DetailLog.EDIT, "Saving new file: " + out.getName() + " (size limit " + job.maxShortSide + ", picture " + job.video
                + ", sound " + job.audio + ", files used " + job.clips.size() + ")");
        if (player != null) player.pause();
        previewEnd = -1;
        exporting = true;
        final AtomicBoolean cancel = new AtomicBoolean(false);
        shrinkCancel = cancel;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);   // the screen stays on while saving
        final long srcSize = sourceSize();
        Logger.log("Media Studio export start: " + out.getAbsolutePath());

        progressDlg = new AlertDialog.Builder(this)
                .setTitle("Please wait")
                .setMessage("Processing, 0 percent done")
                .setCancelable(false)
                .setNegativeButton("Cancel", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancel.set(true);
                        finishExport();
                        DetailLog.toast(DetailLog.EDIT, StudioEditorActivity.this, "Cancelled", Toast.LENGTH_SHORT).show();
                    }
                }))
                .create();
        progressDlg.show();

        new Thread(new Runnable() {
            @Override public void run() {
                final long began = DetailLog.begin(DetailLog.EDIT, "Video export " + out.getName());
                Throwable err = null;
                boolean smaller = false;
                MediaTranscoder.Progress shown = new MediaTranscoder.Progress() {
                    private int spoken = 0;   // last quarter that was said aloud

                    @Override public void onProgress(final int p) {
                        final boolean say = p / 25 > spoken;
                        if (say) spoken = p / 25;
                        runOnUiThread(new Runnable() {
                            @Override public void run() {
                                if (progressDlg != null && !cancel.get()) {
                                    progressDlg.setMessage("Processing, " + p + " percent done");
                                    if (say && progressDlg.getWindow() != null) {
                                        progressDlg.getWindow().getDecorView()
                                                .announceForAccessibility(p + " percent done");
                                    }
                                }
                            }
                        });
                    }
                };
                try {
                    MediaTranscoder.run(StudioEditorActivity.this, job, out, cancel, shown);
                } catch (RuntimeException e) {
                    // usually the video encoder of the phone refusing a big picture
                    if (job.video && !cancel.get() && (job.maxShortSide == 0 || job.maxShortSide > 720)) {
                        Logger.log("Media Studio export failed, trying a smaller picture", e);
                        out.delete();
                        job.maxShortSide = 720;
                        smaller = true;
                        try {
                            MediaTranscoder.run(StudioEditorActivity.this, job, out, cancel, shown);
                        } catch (Throwable again) {
                            err = again;
                        }
                    } else {
                        err = e;
                    }
                } catch (Throwable e) {
                    err = e;
                }
                if (err == null && job.exactSound && !cancel.get()) {   // Trim: exactly the selected length
                    try {
                        int delay = com.wajeeh.fmedit.AacDelay.of(job);
                        if (delay < 0) Logger.log("Trim: the encoder silence could not be measured");
                        try {
                            // the second way of setting the length starts from the file as it was saved
                            untouchedCopy().delete();
                            if (getCacheDir().getUsableSpace() > out.length() * 2) copyFile(out, untouchedCopy());
                        } catch (IOException e) {
                            untouchedCopy().delete();
                            Logger.log("Trim: no spare copy for a second try", e);
                        }
                        Mp4Length.set(out, trimExpectedMs * 1000L, delay);
                        DetailLog.add(DetailLog.EDIT, "Trim exact length set: " + SplitPlan.breakdown(
                                trimExpectedMs * 1000L));
                    } catch (Throwable t) {
                        Logger.log("Trim: exact length could not be set", t);
                    }
                }
                File result = out;
                String videoNote = null;
                if (err == null && job.exactSound && isVideoFile() && job.audio && job.madeSoundEncoder() != null
                        && !cancel.get()) {
                    videoNote = checkVideoSound(job, out, cancel);
                }
                if (err == null && job.exactSound && !isVideoFile() && !cancel.get()) {
                    try {
                        result = checkTrimmed(job, out, cancel);
                    } catch (Throwable t) {
                        Logger.log("Trim: the saved length could not be confirmed", t);
                        err = t;
                    }
                }
                untouchedCopy().delete();
                final File saved = result;
                final String note = videoNote;
                final boolean madeSmaller = smaller;
                final Throwable fe = err;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (cancel.get()) {
                            out.delete();
                            saved.delete();   // the WAV made in place of the M4A
                            DetailLog.cancelled(DetailLog.EDIT, "Video export " + out.getName(), began);
                            return;
                        }
                        if (fe == null) {
                            DetailLog.worked(DetailLog.EDIT, "Video export " + out.getName(), began);
                        } else {
                            DetailLog.failed(DetailLog.EDIT, "Video export " + out.getName(), began, String.valueOf(fe));
                        }
                        if (isFinishing()) {
                            if (fe != null) out.delete();
                            return;
                        }
                        finishExport();
                        if (fe == null) {
                            exportDone(saved, srcSize);
                            if (note != null) askKeepInexact(saved, note);
                            if (!saved.equals(out)) {
                                announceLong("This phone could not make an M4A of exactly the selected time, "
                                        + "so it was saved as WAV instead." + (wavKeptRealLength
                                        ? " The file's real length differs from the selected time; see the log." : ""));
                            }
                            if (madeSmaller) {
                                DetailLog.toast(DetailLog.EDIT, StudioEditorActivity.this,
                                        "This phone could not save the full size, so the picture was saved smaller (720p "
                                                + "at most).", Toast.LENGTH_LONG).show();
                            }
                        } else {
                            out.delete();
                            Logger.log("Media Studio export error", fe);
                            new AlertDialog.Builder(StudioEditorActivity.this)
                                    .setTitle("Could not save")
                                    .setMessage((fe instanceof MediaTranscoder.NoSpaceException ? fe.getMessage()
                                            : "This edit failed: " + (fe.getMessage() != null ? fe.getMessage()
                                            : "this phone could not process the file") + ".")
                                            + " Details are in the log file in the Documents folder.")
                                    .setPositiveButton("Close", null)
                                    .show();
                        }
                    }
                });
            }
        }).start();
    }

    private void finishExport() {
        exporting = false;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        try {
            if (progressDlg != null) progressDlg.dismiss();
        } catch (Throwable ignored) {
        }
        progressDlg = null;
    }

    private long sourceSize() {
        try {
            if ("file".equals(uri.getScheme())) return new File(uri.getPath()).length();
            Cursor c = getContentResolver().query(uri, null, null, null, null);
            if (c != null) {
                try {
                    int idx = c.getColumnIndex(OpenableColumns.SIZE);
                    if (idx >= 0 && c.moveToFirst()) return c.getLong(idx);
                } finally {
                    c.close();
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** The length read back from the new file itself. */
    private String savedLength(File f) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            return fmt(Long.parseLong(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)));
        } catch (Throwable t) {
            Logger.log("Trim: length of the saved file could not be read", t);
            return "could not be read";
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
                // nothing to do
            }
        }
    }

    /** Sound only: WAV keeps the exact length, M4A is small. Video is always MP4. */
    private void chooseTrimFormat(final MediaTranscoder.Job job, final List<long[]> parts) {
        if (isVideoFile()) {
            askNameAndTranscode("_trimmed", job);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Save the sound as")
                .setItems(new String[]{"WAV: exact length, large file", "M4A: small file, exact length"},
                        Tap.w(new DialogInterface.OnClickListener() {
                            @Override public void onClick(DialogInterface d, int which) {
                                if (which == 1) {
                                    askNameAndTranscode("_trimmed", job);
                                    return;
                                }
                                askNameAndRun("_trimmed", ".wav", new OutStarter() {
                                    @Override public void start(File out) {
                                        runWav(parts, out);
                                    }
                                });
                            }
                        }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Decodes a finished file on this phone: {sample rate, channels, number of sound frames}. */
    private long[] decodedSize(File sound, AtomicBoolean cancel) throws Exception {
        List<long[]> all = new java.util.ArrayList<long[]>();
        all.add(new long[]{0, Long.MAX_VALUE});
        File check = new File(getCacheDir(), "trim_check.wav");
        try {
            com.wajeeh.fmedit.WavTrim.run(this, android.net.Uri.fromFile(sound), all, check, cancel,
                    new MediaTranscoder.Progress() {
                        @Override public void onProgress(int p) {
                        }
                    });
            return WavParts.info(check);
        } finally {
            check.delete();
        }
    }

    private File untouchedCopy() {
        return new File(getCacheDir(), "trim_untouched.m4a");
    }

    private static void copyFile(File from, File to) throws IOException {
        java.io.InputStream in = new java.io.FileInputStream(from);
        try {
            FileOutputStream os = new FileOutputStream(to);
            try {
                byte[] buf = new byte[65536];
                for (int n; (n = in.read(buf)) > 0; ) os.write(buf, 0, n);
            } finally {
                os.close();
            }
        } finally {
            in.close();
        }
    }

    /**
     * Counts the sound samples of a saved video on this phone, and tries the second way of setting the length
     * when they are not exact. Returns null when exact, otherwise what to tell the person.
     */
    private String checkVideoSound(MediaTranscoder.Job job, File video, AtomicBoolean cancel) {
        File untouched = untouchedCopy(), first = new File(getCacheDir(), "trim_first.mp4");
        try {
            long[] i = decodedSize(video, cancel);
            int delay = com.wajeeh.fmedit.AacDelay.of(job);
            double wanted = trimExpectedMs * i[0] / 1000.0;
            Logger.log("Trim video check on " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + ", Android " + android.os.Build.VERSION.RELEASE + ": encoder delay " + delay
                    + ", sample rate " + i[0] + ", wanted " + wanted + " samples, got " + i[2]
                    + ", extra (padding) " + (i[2] - wanted));
            if (i[2] * 1000 == trimExpectedMs * i[0]) return null;
            if (delay >= 0 && untouched.exists() && getCacheDir().getUsableSpace() > video.length() * 2) {
                copyFile(video, first);
                boolean better = false;
                try {
                    copyFile(untouched, video);
                    Mp4Length.setGapless(video, trimExpectedMs * 1000L, delay);
                    long[] again = decodedSize(video, cancel);
                    Logger.log("Trim video second check: " + again[2] + " samples");
                    better = again[2] * 1000 == trimExpectedMs * again[0];
                } finally {
                    if (!better) copyFile(first, video);
                }
                if (better) return null;
            }
            return "The sound of this video is " + Math.round(i[2] - wanted) + " samples ("
                    + String.format(java.util.Locale.US, "%.2f", (i[2] - wanted) * 1000 / i[0])
                    + " milliseconds) longer or shorter than the selected time. A minus sign means shorter.";
        } catch (Exception e) {
            Logger.log("Trim: the saved video could not be checked", e);
            return "The length of the sound in this video could not be checked on this phone.";
        } finally {
            untouched.delete();
            first.delete();
        }
    }

    private void askKeepInexact(final File file, String note) {
        new AlertDialog.Builder(this)
                .setTitle("The length is not confirmed exact")
                .setMessage(note + " Do you want to keep the saved file?")
                .setCancelable(false)
                .setPositiveButton("Keep", null)
                .setNegativeButton("Delete", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        if (file.delete()) {
                            MediaScannerConnection.scanFile(StudioEditorActivity.this,
                                    new String[]{file.getAbsolutePath()}, null, null);
                            announceLong("Deleted");
                        }
                    }
                }))
                .show();
    }

    private boolean fitTrimWav(File wav, List<long[]> parts, AtomicBoolean cancel) throws IOException {
        boolean openEnd = parts.get(parts.size() - 1)[1] == Long.MAX_VALUE;
        boolean exact = WavParts.fit(wav, trimExpectedMs, openEnd, parts.size(), cancel);
        long[] i = WavParts.info(wav);
        Logger.log("Trim WAV: " + i[2] + " samples at " + i[0] + " Hz, selected " + trimExpectedMs + " ms, exact "
                + exact);
        return exact;
    }

    /**
     * Decodes the finished M4A on this phone and counts its samples. When they are not exactly the selected
     * time, the M4A is removed and the same selection is saved as WAV. Returns the file that was kept.
     */
    private File checkTrimmed(MediaTranscoder.Job job, File m4a, AtomicBoolean cancel) throws Exception {
        int delay = com.wajeeh.fmedit.AacDelay.of(job);
        long[] size = decodedSize(m4a, cancel);
        long rate = size[0], frames = size[2];
        MediaTranscoder.Progress quiet = new MediaTranscoder.Progress() {
            @Override public void onProgress(int p) {
            }
        };
        long wanted = trimExpectedMs * rate;   // in thousandths of a sample
        boolean exact = frames * 1000 == wanted;
        Logger.log("Trim M4A check on " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                + ", Android " + android.os.Build.VERSION.RELEASE + ": encoder delay " + delay
                + " samples, sample rate " + rate + " Hz, wanted " + (wanted / 1000.0) + " samples, got " + frames
                + ", extra (padding) " + (frames - wanted / 1000.0) + ", length " + (frames * 1000.0 / rate)
                + " ms, exact " + exact);
        if (exact) return m4a;
        // second way: all samples stay in the file and the edit list marks the part to play
        File untouched = untouchedCopy();
        if (delay >= 0 && untouched.exists()) {
            try {
                copyFile(untouched, m4a);
                Mp4Length.setGapless(m4a, trimExpectedMs * 1000L, delay);
                long[] i = decodedSize(m4a, cancel);
                Logger.log("Trim M4A second check: " + i[2] + " samples at " + i[0] + " Hz");
                if (i[2] * 1000 == trimExpectedMs * i[0]) return m4a;
            } catch (IOException e) {
                Logger.log("Trim M4A second way failed", e);
            }
        }
        if (!m4a.delete()) throw new IOException("The inexact M4A could not be removed");
        List<long[]> parts = new java.util.ArrayList<long[]>();
        for (MediaTranscoder.Clip c : job.clips) {
            parts.add(new long[]{c.startUs / 1000, c.endUs < 0 ? Long.MAX_VALUE : c.endUs / 1000});
        }
        String name = m4a.getName();
        File wav = Util.uniqueFile(m4a.getParentFile(), name.substring(0, name.lastIndexOf('.')) + ".wav");
        boolean ok = false;
        try {
            com.wajeeh.fmedit.WavTrim.run(this, uri, parts, wav, cancel, quiet);
            wavKeptRealLength = !fitTrimWav(wav, parts, cancel);
            ok = !cancel.get();
        } finally {
            if (!ok) wav.delete();
        }
        return wav;
    }

    private void runWav(final List<long[]> parts, final File out) {
        if (player != null) player.pause();
        exporting = true;
        final AtomicBoolean cancel = new AtomicBoolean(false);
        shrinkCancel = cancel;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final long srcSize = sourceSize();
        progressDlg = new AlertDialog.Builder(this)
                .setTitle("Please wait")
                .setMessage("Processing, 0 percent done")
                .setCancelable(false)
                .setNegativeButton("Cancel", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        cancel.set(true);
                        finishExport();
                    }
                }))
                .create();
        progressDlg.show();
        new Thread(new Runnable() {
            @Override public void run() {
                Throwable err = null;
                boolean exact = true;
                try {
                    com.wajeeh.fmedit.WavTrim.run(StudioEditorActivity.this, uri, parts, out, cancel,
                            new MediaTranscoder.Progress() {
                                @Override public void onProgress(final int p) {
                                    runOnUiThread(new Runnable() {
                                        @Override public void run() {
                                            if (progressDlg != null && !cancel.get()) {
                                                progressDlg.setMessage("Processing, " + p + " percent done");
                                            }
                                        }
                                    });
                                }
                            });
                    if (!cancel.get()) exact = fitTrimWav(out, parts, cancel);
                } catch (Throwable t) {
                    err = t;
                }
                final Throwable fe = err;
                final boolean isExact = exact;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (cancel.get() || fe != null) out.delete();
                        if (cancel.get() || isFinishing()) return;
                        finishExport();
                        if (fe == null) {
                            exportDone(out, srcSize);
                            if (!isExact) announceLong("Note: the file ends earlier or later than the selected time, "
                                    + "because its real length differs from the length shown. All real sound was kept.");
                        } else {
                            Logger.log("Trim WAV export error", fe);
                            announceLong("This file could not be saved as WAV: " + fe.getMessage()
                                    + ". No file was kept. Details are in the log file.");
                        }
                    }
                });
            }
        }).start();
    }

    private void exportDone(final File out, long srcSize) {
        Util.changeStamp = System.currentTimeMillis();
        try {
            MediaScannerConnection.scanFile(this, new String[]{out.getAbsolutePath()}, null, null);
        } catch (Throwable ignored) {
        }
        String msg = "Saved as a new file:\n" + out.getName() + "\nFolder: " + out.getParentFile().getName() + "\nSize: "
                + Util.humanSize(out.length());
        if (srcSize > 0) msg += "\nOriginal size: " + Util.humanSize(srcSize);
        if ("Trim".equals(out.getParentFile().getName())) {
            msg += "\nSelected length: " + fmt(trimExpectedMs) + "\nSaved file length: " + savedLength(out);
        }
        Logger.log("Media Studio export done: " + out.getAbsolutePath() + " " + out.length());
        new AlertDialog.Builder(this)
                .setTitle("Done")
                .setMessage(msg)
                .setPositiveButton("Open the new file", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Intent i = new Intent(StudioEditorActivity.this, StudioEditorActivity.class);
                        i.putExtra("path", out.getAbsolutePath());
                        startActivity(i);
                        finish();
                    }
                }))
                .setNeutralButton("Share", Tap.w(new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        Util.share(StudioEditorActivity.this, out);
                    }
                }))
                .setNegativeButton("Done, back to the tools", null)
                .setOnDismissListener(new DialogInterface.OnDismissListener() {
                    @Override public void onDismiss(DialogInterface d) {
                        toolFinished();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ lifecycle

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (!exporting && player != null) player.pause();
        handler.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        if (shrinkCancel != null) shrinkCancel.set(true);
        handler.removeCallbacks(ticker);
        if (player != null) {
            player.release();
            player = null;
        }
        super.onDestroy();
    }
}

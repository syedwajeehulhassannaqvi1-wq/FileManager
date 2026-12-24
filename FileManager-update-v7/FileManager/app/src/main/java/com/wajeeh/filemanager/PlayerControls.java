package com.wajeeh.filemanager;

import android.app.Activity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;

/**
 * The row of playback buttons of the audio and video player:
 * Previous, Rewind, Play/Pause, Forward, Next. Every button has a spoken name for screen readers.
 */
final class PlayerControls {

    final LinearLayout row;
    final Button prev, rew, play, fwd, next;

    /** item: "track" or "video", used in the spoken names of Previous and Next. */
    PlayerControls(Activity a, String item) {
        row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        // Rewind stays on the left and Forward on the right, also when the phone language is right to left
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        prev = add(a, "Previous", "Previous " + item);
        rew = add(a, "Back", "Rewind");
        play = add(a, "Pause", "Pause");
        fwd = add(a, "Forward", "Forward");
        next = add(a, "Next", "Next " + item);
    }

    private Button add(Activity a, String text, String spoken) {
        float d = a.getResources().getDisplayMetrics().density;
        Button b = new Button(a);
        b.setText(text);
        b.setContentDescription(spoken);
        b.setTextSize(13);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight((int) (64 * d));
        b.setPadding((int) (2 * d), 0, (int) (2 * d), 0);
        row.addView(b, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        return b;
    }

    /** Visible text and spoken name of Play/Pause. Only changed when needed, so screen readers stay quiet. */
    static void setPlaying(Button b, boolean playing) {
        String s = playing ? "Pause" : "Play";
        if (!s.contentEquals(b.getText())) b.setText(s);
        if (!s.contentEquals(String.valueOf(b.getContentDescription()))) b.setContentDescription(s);
    }

    static void setStep(Button rew, Button fwd, long seconds) {
        boolean minutes = seconds >= 60 && seconds % 60 == 0;
        long n = minutes ? seconds / 60 : seconds;
        String shortTime = n + (minutes ? " min" : " s");
        String spokenTime = n + (minutes ? (n == 1 ? " minute" : " minutes") : " seconds");
        set(rew, "Back " + shortTime, "Rewind " + spokenTime);
        set(fwd, "Forward " + shortTime, "Forward " + spokenTime);
    }

    private static void set(Button b, String text, String spoken) {
        if (!text.contentEquals(b.getText())) b.setText(text);
        if (!spoken.contentEquals(String.valueOf(b.getContentDescription()))) b.setContentDescription(spoken);
    }
}

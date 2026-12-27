package com.wajeeh.filemanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.DialogInterface;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.CompoundButton;
import android.widget.ListView;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

/**
 * Puts a line in the logs for every button, box, list row, slider and dialog choice, then does exactly
 * what the wrapped listener did before. Typed text is never read. Writing a line can never stop the action.
 */
final class Tap {
    private Tap() {
    }

    static View.OnClickListener w(final View.OnClickListener l) {
        if (l == null) return null;
        return new View.OnClickListener() {
            @Override public void onClick(View v) {
                note(v, "Button: ", "");
                l.onClick(v);
            }
        };
    }

    static View.OnLongClickListener w(final View.OnLongClickListener l) {
        if (l == null) return null;
        return new View.OnLongClickListener() {
            @Override public boolean onLongClick(View v) {
                note(v, "Long press: ", "");
                return l.onLongClick(v);
            }
        };
    }

    static CompoundButton.OnCheckedChangeListener w(final CompoundButton.OnCheckedChangeListener l) {
        if (l == null) return null;
        return new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton b, boolean on) {
                note(b, "Box: ", on ? " = ON" : " = OFF");
                l.onCheckedChanged(b, on);
            }
        };
    }

    static RadioGroup.OnCheckedChangeListener w(final RadioGroup.OnCheckedChangeListener l) {
        if (l == null) return null;
        return new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int id) {
                View chosen = g.findViewById(id);
                if (chosen != null) note(chosen, "Option chosen: ", "");
                l.onCheckedChanged(g, id);
            }
        };
    }

    static AdapterView.OnItemClickListener w(final AdapterView.OnItemClickListener l) {
        if (l == null) return null;
        return new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                note(v, "List item: ", ", number " + (pos + 1));
                l.onItemClick(p, v, pos, id);
            }
        };
    }

    static AdapterView.OnItemLongClickListener w(final AdapterView.OnItemLongClickListener l) {
        if (l == null) return null;
        return new AdapterView.OnItemLongClickListener() {
            @Override public boolean onItemLongClick(AdapterView<?> p, View v, int pos, long id) {
                note(v, "Long press on list item: ", ", number " + (pos + 1));
                return l.onItemLongClick(p, v, pos, id);
            }
        };
    }

    static AdapterView.OnItemSelectedListener w(final AdapterView.OnItemSelectedListener l) {
        if (l == null) return null;
        return new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (v != null) note(v, "Selected: ", "");
                l.onItemSelected(p, v, pos, id);
            }

            @Override public void onNothingSelected(AdapterView<?> p) {
                l.onNothingSelected(p);
            }
        };
    }

    static SeekBar.OnSeekBarChangeListener w(final SeekBar.OnSeekBarChangeListener l) {
        if (l == null) return null;
        return new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;

            @Override public void onProgressChanged(SeekBar s, int value, boolean fromUser) {
                // a screen reader moves the slider without a touch
                if (fromUser && !dragging) note(s, "Slider: ", " = " + value);
                l.onProgressChanged(s, value, fromUser);
            }

            @Override public void onStartTrackingTouch(SeekBar s) {
                dragging = true;
                l.onStartTrackingTouch(s);
            }

            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                note(s, "Slider: ", " = " + s.getProgress());
                l.onStopTrackingTouch(s);
            }
        };
    }

    /** For a tick box or option that had no listener of its own. */
    static void box(CompoundButton b) {
        b.setOnCheckedChangeListener(w(new CompoundButton.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(CompoundButton button, boolean on) {
            }
        }));
    }

    static DialogInterface.OnClickListener w(final DialogInterface.OnClickListener l) {
        return new DialogInterface.OnClickListener() {
            @Override public void onClick(DialogInterface d, int which) {
                dialog(d, which);
                if (l != null) l.onClick(d, which);
            }
        };
    }

    private static void dialog(DialogInterface d, int which) {
        if (!DetailLog.isEnabled() || !(d instanceof AlertDialog)) return;
        try {
            AlertDialog a = (AlertDialog) d;
            String label = null;
            if (which < 0) {
                if (a.getButton(which) != null) label = String.valueOf(a.getButton(which).getText());
                boxes(a.getContext(), a.getWindow().getDecorView());
            } else {
                ListView list = a.getListView();
                if (list != null && which < list.getCount()) label = String.valueOf(list.getItemAtPosition(which));
            }
            add(a.getContext(), "Dialog choice: " + (label == null ? "number " + (which + 1) : label));
        } catch (Throwable ignored) {
            // logs must never stop the action
        }
    }

    /** The state of the tick boxes and options of a dialog, when one of its buttons is used. */
    private static void boxes(Context c, View v) {
        if (v instanceof CompoundButton) {
            CompoundButton b = (CompoundButton) v;
            add(c, "Dialog box: " + b.getText() + (b.isChecked() ? " = ON" : " = OFF"));
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) boxes(c, g.getChildAt(i));
        }
    }

    private static void note(View v, String kind, String tail) {
        if (!DetailLog.isEnabled()) return;
        try {
            String label = label(v);
            add(v.getContext(), kind + (label == null ? "(no name)" : label) + tail);
        } catch (Throwable ignored) {
            // logs must never stop the action
        }
    }

    private static String label(View v) {
        CharSequence d = v.getContentDescription();
        if (d != null && d.length() > 0) return d.toString();
        if (v instanceof TextView) {
            CharSequence t = ((TextView) v).getText();
            // never the text typed into a field
            if (!(v instanceof android.widget.EditText) && t != null && t.length() > 0) return t.toString();
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                String s = label(g.getChildAt(i));
                if (s != null) return s;
            }
        }
        return null;
    }

    private static void add(Context c, String message) {
        while (c instanceof ContextWrapper && !(c instanceof Activity)) c = ((ContextWrapper) c).getBaseContext();
        if (c instanceof Activity) {
            Activity a = (Activity) c;
            DetailLog.add(DetailLog.sectionFor(a), message + " (" + DetailLog.screenName(a) + ")");
        } else {
            DetailLog.add(DetailLog.GENERAL, message);
        }
    }
}

package com.wajeeh.filemanager;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

public class RowAdapter extends BaseAdapter {
    public interface Listener {
        void onOpen(int pos);
        void onMore(int pos);
    }

    public interface LongListener {
        boolean onLongPress(int pos);
    }

    private LongListener longListener;

    public void setLongListener(LongListener l) {
        longListener = l;
    }

    private final Context ctx;
    private final Listener listener;
    private final List<String> labels = new ArrayList<String>();
    private final List<String> names = new ArrayList<String>();
    private final List<Boolean> hasMore = new ArrayList<Boolean>();
    private final List<Boolean> moreButton = new ArrayList<Boolean>();
    private final List<Integer> selState = new ArrayList<Integer>();

    public RowAdapter(Context ctx, Listener l) {
        this.ctx = ctx;
        this.listener = l;
    }

    public void clear() {
        labels.clear();
        names.clear();
        hasMore.clear();
        moreButton.clear();
        selState.clear();
    }

    public void add(String label, String name, boolean more) {
        add(label, name, more, 0);
    }

    public void add(String label, String name, boolean more, int sel) {
        labels.add(label);
        names.add(name);
        hasMore.add(more);
        moreButton.add(true);
        selState.add(sel);
    }

    public void setLabel(int pos, String label) {
        if (pos >= 0 && pos < labels.size()) labels.set(pos, label);
    }

    public void hideMoreButtonOfLastRow() {
        if (!moreButton.isEmpty()) moreButton.set(moreButton.size() - 1, false);
    }

    public void setSelected(int pos, boolean on) {
        if (pos >= 0 && pos < selState.size() && selState.get(pos) != 0) selState.set(pos, on ? 2 : 1);
    }

    @Override public int getCount() { return labels.size(); }
    @Override public Object getItem(int i) { return labels.get(i); }
    @Override public long getItemId(int i) { return i; }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }

    private static class Holder {
        LinearLayout row;
        TextView check;
        TextView tv;
        Button more;
    }

    @Override
    public View getView(final int pos, View convert, ViewGroup parent) {
        Holder h;
        if (convert == null) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            h = new Holder();
            h.row = row;
            h.check = new TextView(ctx);
            h.check.setTextSize(22);
            h.check.setGravity(Gravity.CENTER);
            h.check.setPadding(dp(14), 0, 0, 0);
            h.check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(h.check, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            h.tv = new TextView(ctx);
            h.tv.setTextSize(16);
            h.tv.setMinHeight(dp(56));
            h.tv.setGravity(Gravity.CENTER_VERTICAL);
            h.tv.setPadding(dp(16), dp(8), dp(8), dp(8));
            h.tv.setTextColor(0xFF000000);
            row.addView(h.tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            h.more = new Button(ctx);
            h.more.setText("More");
            h.more.setAllCaps(false);
            row.addView(h.more, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            row.setTag(h);
            convert = row;
        } else {
            h = (Holder) convert.getTag();
        }
        h.tv.setText(labels.get(pos));
        int sel = selState.get(pos);
        if (sel == 0) {
            h.check.setVisibility(View.GONE);
            h.tv.setContentDescription(null);
            h.row.setBackgroundColor(0x00000000);
            h.tv.setPadding(dp(16), dp(8), dp(8), dp(8));
        } else {
            boolean on = sel == 2;
            h.check.setVisibility(View.VISIBLE);
            h.check.setText(on ? "\u2714" : "\u25CB");
            h.check.setTextColor(on ? 0xFF0B57D0 : 0xFF777777);
            h.row.setBackgroundColor(on ? 0xFFD3E3FD : 0x00000000);
            h.tv.setContentDescription((on ? "Selected, " : "Not selected, ") + labels.get(pos));
            h.tv.setPadding(dp(10), dp(8), dp(8), dp(8));
        }
        final boolean more = hasMore.get(pos);
        h.tv.setOnClickListener(Tap.w(new View.OnClickListener() {
            @Override public void onClick(View v) { listener.onOpen(pos); }
        }));
        if (more) {
            h.tv.setOnLongClickListener(Tap.w(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    if (longListener != null && longListener.onLongPress(pos)) return true;
                    listener.onMore(pos);
                    return true;
                }
            }));
            h.more.setVisibility(moreButton.get(pos) ? View.VISIBLE : View.GONE);
            h.more.setContentDescription("More options for " + names.get(pos));
            h.more.setOnClickListener(Tap.w(new View.OnClickListener() {
                @Override public void onClick(View v) { listener.onMore(pos); }
            }));
        } else {
            if (longListener != null) {
                h.tv.setOnLongClickListener(Tap.w(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View v) { return longListener.onLongPress(pos); }
                }));
            } else {
                h.tv.setOnLongClickListener(null);
            }
            h.more.setVisibility(View.GONE);
        }
        return convert;
    }
}

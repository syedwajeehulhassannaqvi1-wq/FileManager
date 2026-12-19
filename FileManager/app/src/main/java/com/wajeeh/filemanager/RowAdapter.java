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

/** List rows: item text (tap = open) + a "More" button (zip, extract, share, trash ...). */
public class RowAdapter extends BaseAdapter {

    public interface Listener {
        void onOpen(int pos);
        void onMore(int pos);
    }

    /** Optional: lets a screen use long press for something else (e.g. selecting). Return true if handled. */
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

    public RowAdapter(Context ctx, Listener l) {
        this.ctx = ctx;
        this.listener = l;
    }

    public void clear() {
        labels.clear();
        names.clear();
        hasMore.clear();
    }

    public void add(String label, String name, boolean more) {
        labels.add(label);
        names.add(name);
        hasMore.add(more);
    }

    @Override public int getCount() { return labels.size(); }
    @Override public Object getItem(int i) { return labels.get(i); }
    @Override public long getItemId(int i) { return i; }

    private int dp(int v) {
        return (int) (v * ctx.getResources().getDisplayMetrics().density);
    }

    private static class Holder {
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
        final boolean more = hasMore.get(pos);
        h.tv.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { listener.onOpen(pos); }
        });
        if (more) {
            h.tv.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View v) {
                    if (longListener != null && longListener.onLongPress(pos)) return true;
                    listener.onMore(pos);
                    return true;
                }
            });
            h.more.setVisibility(View.VISIBLE);
            h.more.setContentDescription("More options for " + names.get(pos));
            h.more.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { listener.onMore(pos); }
            });
        } else {
            h.tv.setOnLongClickListener(null);
            h.more.setVisibility(View.GONE);
        }
        return convert;
    }
}

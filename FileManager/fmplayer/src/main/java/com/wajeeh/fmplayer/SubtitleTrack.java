package com.wajeeh.fmplayer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

public final class SubtitleTrack {
    private static final int LOOK_BACK = 16;

    private final List<SubtitleCue> cues;

    public SubtitleTrack(List<SubtitleCue> list) {
        List<SubtitleCue> c = new ArrayList<SubtitleCue>(list);
        Collections.sort(c, new Comparator<SubtitleCue>() {
            @Override public int compare(SubtitleCue a, SubtitleCue b) {
                return a.startMs < b.startMs ? -1 : (a.startMs > b.startMs ? 1 : 0);
            }
        });
        this.cues = c;
    }

    public int size() {
        return cues.size();
    }

    public SubtitleCue get(int i) {
        return cues.get(i);
    }

    public String textAt(long ms) {
        int lo = 0, hi = cues.size() - 1, found = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (cues.get(mid).startMs <= ms) {
                found = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        if (found < 0) return null;
        StringBuilder sb = null;
        int from = Math.max(0, found - LOOK_BACK);
        for (int i = from; i <= found; i++) {
            SubtitleCue c = cues.get(i);
            if (c.endMs > ms && c.startMs <= ms) {
                if (sb == null) sb = new StringBuilder();
                else sb.append('\n');
                sb.append(c.text);
            }
        }
        return sb == null ? null : sb.toString();
    }

    public static SubtitleTrack fromSamples(long[] startsMs, String[] texts, int count) {
        List<SubtitleCue> list = new ArrayList<SubtitleCue>();
        for (int i = 0; i < count; i++) {
            if (texts[i] == null || texts[i].length() == 0) continue;
            long maxShow = 1500 + 60L * texts[i].length();
            if (maxShow < 2000) maxShow = 2000;
            if (maxShow > 7000) maxShow = 7000;
            long end = startsMs[i] + maxShow;
            if (i + 1 < count && startsMs[i + 1] > startsMs[i] && startsMs[i + 1] < end) end = startsMs[i + 1];
            list.add(new SubtitleCue(startsMs[i], end, texts[i]));
        }
        return new SubtitleTrack(list);
    }
}

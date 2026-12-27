package com.wajeeh.filemanager;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

public class TrimTimelineTests {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        TrimTimeline t = new TrimTimeline(10000);
        check(t.unchanged(10000) && t.length() == 10000, "new");
        check(t.remove(3000, 5000) && t.length() == 8000, "centre delete");
        check(t.toSource(2999) == 2999 && t.toSource(3000) == 5000, "joined");
        check(t.jumpFrom(4999) == -1 && t.jumpFrom(4960) == -1 && t.jumpFrom(4959) == 5000, "tolerance");
        check(t.jumpFrom(3000) == 5000 && t.jumpFrom(100) == -1 && t.jumpFrom(10000) == -2, "jump");
        check(t.keptUs(2999999) && !t.keptUs(3000000) && !t.keptUs(4999999) && t.keptUs(5000000), "pictures");
        check(t.toEdited(4000) == 3000 && t.toEdited(6000) == 4000, "edited time");
        check(t.keep(1000, 4000) && t.length() == 3000, "delete outside");
        check(t.range(0, 3000).size() == 2, "two parts");
        check(!t.remove(0, 3000) && !t.keep(5, 5) && t.length() == 3000, "refuses empty result");

        // random edits compared with a simple millisecond-by-millisecond list
        Random r = new Random(1);
        for (int run = 0; run < 2000; run++) {
            TrimTimeline x = new TrimTimeline(500);
            List<Integer> m = new ArrayList<Integer>();
            for (int i = 0; i < 500; i++) m.add(i);
            for (int op = 0; op < 8 && m.size() > 1; op++) {
                int a = r.nextInt(m.size()), b = a + 1 + r.nextInt(m.size() - a);
                if (r.nextBoolean()) {
                    if (x.keep(a, b)) m = new ArrayList<Integer>(m.subList(a, b));
                } else if (x.remove(a, b)) {
                    m.subList(a, b).clear();
                }
                check(x.length() == m.size(), "length");
                for (int i = 0; i < m.size(); i++) {
                    check(x.toSource(i) == m.get(i) && x.toEdited(m.get(i)) == i, "map");
                }
            }
        }
        System.out.println("TrimTimeline tests passed");
    }
}

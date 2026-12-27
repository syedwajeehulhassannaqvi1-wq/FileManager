package com.wajeeh.filemanager;

public class StepTimeTests {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) {
        long v = 7253;
        for (int i = 1; i <= 4; i++) {
            v = StepTime.move(v, StepTime.ms(0, 1), 1, 0, 600000);
            check(v == 7253 + i * 60000L);   // minutes never change the milliseconds
        }
        check(StepTime.ms(1, 60) == 60000 && StepTime.ms(2, 1000) == 1000);
        check(StepTime.move(500, 1000, -1, 0, 9000) == 0);
        check(StepTime.move(8500, 1000, 1, 0, 9000) == 9000);
        TrimTimeline t = new TrimTimeline(90000);
        check(t.remove(10000, 70000) && t.length() == 30000 && t.toSource(10000) == 70000);
        System.out.println("StepTime tests passed");
    }
}

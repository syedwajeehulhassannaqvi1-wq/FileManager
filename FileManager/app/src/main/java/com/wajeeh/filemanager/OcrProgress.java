package com.wajeeh.filemanager;

/**
 * Keeps count of the pages while a PDF is being read with OCR, and writes the words shown to the person.
 * Plain Java, no Android classes. Used only on the UI thread.
 */
final class OcrProgress {

    /** What happened to a finished page. */
    static final int OCR_DONE = 0, HAD_TEXT = 1, NOTHING_FOUND = 2;

    private final int total;
    private int finished;
    private int ocrPages;

    OcrProgress(int total) {
        this.total = total;
    }

    int total() { return total; }

    int finished() { return finished; }

    /** The next page is finished. Returns its line, for example "✓ Page 2 of 10: OCR done". */
    String pageFinished(int result) {
        finished++;
        String head = "Page " + finished + " of " + total + ": ";
        if (result == HAD_TEXT) return "✓ " + head + "already has text, OCR not needed";
        if (result == NOTHING_FOUND) return "✗ " + head + "OCR found no text";
        ocrPages++;
        return "✓ " + head + "OCR done";
    }

    String reading(int page) {
        return "OCR running: reading page " + page + " of " + total + "...";
    }

    String counts() {
        return "Finished " + finished + " of " + total + " pages (" + percent() + "%), " + (total - finished)
                + " left. Read by OCR: " + ocrPages;
    }

    int percent() {
        return total <= 0 ? 0 : (int) (finished * 100L / total);
    }

    /** The heading at the end; complete is false if reading stopped with an error. */
    String end(boolean complete) {
        if (complete && finished == total) return "Finished all " + total + (total == 1 ? " page" : " pages") + ". Tap to hide.";
        return "OCR stopped after " + finished + " of " + total + " pages. Tap to hide.";
    }
}

import com.wajeeh.fmpdf.ArabicOcr;
import java.awt.*;
import java.awt.image.BufferedImage;

public class ArabicOcrTest {
    static BufferedImage img(int w, int h, Font f, String[] s, int x, int y) {
        BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, w, h);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.BLACK); g.setFont(f);
        for (int i = 0; i < s.length; i++) g.drawString(s[i], x, y + i * 130);
        return b;
    }
    static int[] rgb(BufferedImage b) { return b.getRGB(0, 0, b.getWidth(), b.getHeight(), null, 0, b.getWidth()); }
    public static void main(String[] args) {
        String[] fonts = {"DejaVu Sans", "FreeSerif"};
        ArabicOcr ocr = new ArabicOcr();
        for (String name : fonts) {
            Font f = new Font(name, Font.PLAIN, 64);
            int unit = (int) Math.round(f.createGlyphVector(new java.awt.font.FontRenderContext(null, true, true), "ا").getVisualBounds().getHeight());
            for (ArabicOcr.Sample s : ArabicOcr.samples()) {
                BufferedImage b = img(256, 192, f, new String[]{s.draw}, 80, 120);
                boolean[] ink = new boolean[256 * 192];
                int[] px = rgb(b);
                for (int i = 0; i < ink.length; i++) ink[i] = (px[i] & 255) < 128;
                ocr.teach(s, ink, 256, 192, 120, unit);
            }
        }
        String[][] texts = {{"یہ کتاب اردو میں ہے", "آج موسم بہت اچھا ہے"}, {"بسم الله الرحمن الرحيم", "هذا الكتاب مفيد جدا"}};
        for (String name : fonts) for (String[] t : texts) {
            BufferedImage b = img(1400, 320, new Font(name, Font.PLAIN, 56), t, 100, 100);
            long start = System.currentTimeMillis();
            String got = ocr.read(rgb(b), 1400, 320), want = String.join("\n", t);
            System.out.printf("%s: %.0f%% joined=%b %dms%n%s%n", name, 100.0 * Math.max(0, 1 - (double) OcrTest.distance(want, got) / want.length()),
                    ArabicOcr.looksJoined(rgb(b), 1400, 320), System.currentTimeMillis() - start, got);
        }
        String[] en = {"The quick brown fox jumps over the lazy dog.", "Please keep this copy for your records."};
        for (String name : new String[]{"SansSerif", "Serif"})
            System.out.println("English looks joined: " + ArabicOcr.looksJoined(rgb(img(1400, 320, new Font(name, Font.PLAIN, 38), en, 40, 70)), 1400, 320));
    }
}

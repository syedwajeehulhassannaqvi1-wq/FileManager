import com.wajeeh.fmpdf.Ocr;
import java.awt.*;
import java.awt.image.BufferedImage;

public class OcrTest {
    static BufferedImage img(int w, int h) {
        BufferedImage b = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        return b;
    }
    static void draw(BufferedImage b, Font f, String s, int x, int y) {
        Graphics2D g = b.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.BLACK);
        g.setFont(f);
        g.drawString(s, x, y);
    }
    static int distance(String a, String b) {
        int[] d = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) d[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = d[0];
            d[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int t = d[j];
                d[j] = Math.min(Math.min(d[j] + 1, d[j - 1] + 1), prev + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                prev = t;
            }
        }
        return d[b.length()];
    }
    public static void main(String[] args) {
        Ocr ocr = new Ocr();
        for (String name : new String[]{"SansSerif", "Serif", "Monospaced"}) {
            for (int style : new int[]{Font.PLAIN, Font.BOLD}) {
                Font f = new Font(name, style, 64);
                int cap = (int) Math.round(f.createGlyphVector(new java.awt.font.FontRenderContext(null, true, true), "H")
                        .getVisualBounds().getHeight());
                for (char c : Ocr.CHARS.toCharArray()) {
                    BufferedImage b = img(128, 128);
                    draw(b, f, String.valueOf(c), 30, 90);
                    boolean[] ink = new boolean[128 * 128];
                    for (int i = 0; i < ink.length; i++) ink[i] = (b.getRGB(i % 128, i / 128) & 255) < 128;
                    ocr.teach(c, ink, 128, 128, 90, cap);
                }
            }
        }
        String[] text = {"The quick brown fox jumps over the lazy dog.", "Invoice Number: 4821, Date: 23/12/2026",
                "Total amount (with tax) is $1,950.75 only!", "Please keep this copy for your records."};
        for (String name : new String[]{"SansSerif", "Serif", "Liberation Sans", "Liberation Serif", "Carlito"}) {
            Font f = new Font(name, Font.PLAIN, 38);
            BufferedImage b = img(1600, 400);
            for (int i = 0; i < text.length; i++) draw(b, f, text[i], 40, 70 + i * 80);
            long t = System.currentTimeMillis();
            String got = ocr.read(b.getRGB(0, 0, 1600, 400, null, 0, 1600), 1600, 400);
            String want = String.join("\n", text);
            System.out.printf("%s (%s): %.1f%% %d ms%n", name, f.getFamily(),
                    100.0 * (1 - (double) distance(want, got) / want.length()), System.currentTimeMillis() - t);
            if (name.startsWith("Liberation S")) System.out.println(got);
        }
    }
}

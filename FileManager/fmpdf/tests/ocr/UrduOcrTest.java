import com.wajeeh.fmpdf.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.util.Random;

/** java UrduOcrTest [nastaliq-font-file]. Without a font file the ligature reader is tried with FreeSerif (Naskh). */
public class UrduOcrTest {
    static BufferedImage page(Font f, String[][] columns, double angle, boolean scan) {
        BufferedImage b = new BufferedImage(1600, 700, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, 1600, 700);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.rotate(Math.toRadians(angle), 800, 350);
        g.setColor(Color.BLACK); g.setFont(f);
        for (int c = 0; c < columns.length; c++)
            for (int i = 0; i < columns[c].length; i++) {
                int right = columns.length == 1 ? 1450 : (c == 0 ? 1500 : 700);
                g.drawString(columns[c][i], right - g.getFontMetrics().stringWidth(columns[c][i]), 150 + i * 150);
            }
        if (scan) {   // grey, unevenly lit paper with noise
            Random r = new Random(1);
            for (int y = 0; y < 700; y++)
                for (int x = 0; x < 1600; x++) {
                    int v = b.getRGB(x, y) & 255, paper = 235 - x * 110 / 1600;
                    int out = Math.max(0, Math.min(255, v * paper / 255 + r.nextInt(25) - 12));
                    b.setRGB(x, y, out * 0x10101);
                }
        }
        return b;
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

    static Font pageFont;   // set to test a font or size that was not taught

    public static void main(String[] args) throws Exception {
        Font f = args.length > 0 ? Font.createFont(Font.TRUETYPE_FONT, new java.io.File(args[0])).deriveFont(64f)
                : new Font("FreeSerif", Font.PLAIN, 64);
        ArabicOcr naskh = new ArabicOcr();
        int alef = (int) Math.round(f.createGlyphVector(new java.awt.font.FontRenderContext(null, true, true), "ا").getVisualBounds().getHeight());
        boolean[] ink = new boolean[640 * 384];
        NastaliqOcr lig = new NastaliqOcr();
        for (ArabicOcr.Sample s : ArabicOcr.samples()) {
            draw(f, s.draw, ink);
            naskh.teach(s, ink, 640, 384, 250, alef);
        }
        for (String s : lig.samples()) {
            draw(f, s, ink);
            lig.teach(s, ink, 640, 384, alef);
        }
        String[][] one = {{"یہ کتاب اردو میں ہے", "آج موسم بہت اچھا ہے", "حکومت نے نیا اعلان کیا"}};
        String[][] two = {{"پاکستان ایک ملک ہے", "لاہور بڑا شہر ہے"}, {"بچے سکول جاتے ہیں", "پانی زندگی ہے"}};
        Object[][] cases = {{"clean", one, 0.0, false}, {"scan", one, 0.0, true}, {"tilted scan", one, 2.0, true}, {"two columns", two, 0.0, false}};
        for (Object[] c : cases) {
            String[][] text = (String[][]) c[1];
            StringBuilder want = new StringBuilder();
            for (String[] col : text) for (String l : col) want.append(l).append('\n');
            BufferedImage b = page(pageFont == null ? f : pageFont, text, (Double) c[2], (Boolean) c[3]);
            int[] px = b.getRGB(0, 0, 1600, 700, null, 0, 1600);
            StringBuilder a = new StringBuilder(), n = new StringBuilder();
            double cost = 0;
            long t = System.currentTimeMillis();
            for (PageImage.Block block : PageImage.blocks(px, 1600, 700)) {
                a.append(naskh.read(block.ink, block.w, block.h)).append('\n');
                n.append(lig.read(block.ink, block.w, block.h)).append('\n');
                cost = Math.max(cost, lig.lastCost());
            }
            String w = want.toString().trim();
            System.out.printf("== %s: old pipeline %.0f%%, letter reader %.0f%%, ligature reader %.0f%% (misfit %.3f, %d ms)%n%s%n", c[0],
                    score(w, naskh.read(px, 1600, 700)), score(w, a.toString().trim().replaceAll("\n+", "\n")),
                    score(w, n.toString().trim().replaceAll("\n+", "\n")), cost, System.currentTimeMillis() - t, n.toString().trim());
        }
    }

    static double score(String want, String got) {
        return 100.0 * Math.max(0, 1 - (double) distance(want, got) / want.length());
    }

    static void draw(Font f, String s, boolean[] ink) {
        BufferedImage b = new BufferedImage(640, 384, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = b.createGraphics();
        g.setColor(Color.WHITE); g.fillRect(0, 0, 640, 384);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(Color.BLACK); g.setFont(f);
        g.drawString(s, 120, 250);
        int[] px = b.getRGB(0, 0, 640, 384, null, 0, 640);
        for (int i = 0; i < ink.length; i++) ink[i] = (px[i] & 255) < 128;
    }
}

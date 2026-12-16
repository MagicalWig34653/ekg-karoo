import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.*;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Fasst Einzelbilder zu beschrifteten Bögen zusammen: links hell, rechts dunkel, je Zeile ein Zustand.
 * Aufruf: java tools/Bogen.java docs/bilder docs/boegen
 * Feld-Bilder werden auf das Feld beschnitten (der Rest der Testseite ist leer).
 */
public class Bogen {
    static final Map<String, String> TITEL = new LinkedHashMap<>();
    static final String[][] BOEGEN = {
        {"1-feld-fahrt", "B08", "B09", "B10", "B12", "B13"},
        {"2-feld-gross-und-stoerungen", "B14", "B15", "B11-feld-gurt-weg-", "B16", "B17-feld-speicher-knapp-"},
        {"3-einrichtung", "B01", "B02", "B03", "B04", "B05", "B06", "B07", "B31", "B32"},
        {"4-liste-und-export", "B18", "B19", "B20", "B21", "B22", "B23", "B24", "B25", "B26", "B27"},
        {"5-updates", "B28", "B29", "B30", "B33", "B34"},
    };
    static {
        String[] t = {"B01", "Erster Start: Hinweis", "B02", "Gurt wählen (Gurt-Eintrag im Test vorgetäuscht)",
            "B03", "Bluetooth aus (im Test vorgetäuscht)", "B04", "Kein Gurt gefunden", "B05", "Kontakt gut", "B06", "Kontakt schlecht",
            "B07", "Einstellungen", "B08", "Feld: aus", "B09", "Feld: erste 10 Sekunden", "B10", "Feld: läuft", "B11", "Feld: Gurt weg",
            "B12", "Feld: einmal STOPP getippt", "B13", "Feld: gestoppt", "B14", "Feld groß: läuft", "B15", "Feld: Auto-Pause",
            "B16", "Feld: Kontakt schlecht", "B17", "Feld: Speicher knapp", "B18", "Vorschau 10 s", "B19", "Liste", "B20", "Liste leer",
            "B21", "Detail", "B22", "Löschen: Rückfrage", "B23", "Export läuft", "B24", "Export fertig", "B25", "Export gescheitert", "B26", "Liste: exportiert", "B27", "Löschfrage: schon exportiert",
            "B28", "Version: keine Adresse", "B29", "Neue Version gefunden", "B30", "Liste: neue Version", "B31", "Kontakt mit MIT-BIH",
            "B32", "Gurtseite: Beispielquellen", "B33", "Version aktuell", "B34", "Adresse nicht erreichbar"};
        for (int i = 0; i < t.length; i += 2) TITEL.put(t[i], t[i + 1]);
    }

    public static void main(String[] args) throws Exception {
        File in = new File(args[0]), out = new File(args[1]);
        out.mkdirs();
        for (String[] bogen : BOEGEN) {
            List<File> hell = new ArrayList<>();
            for (int i = 1; i < bogen.length; i++) {
                String p = bogen[i];
                File[] f = in.listFiles((d, n) -> n.startsWith(p) && n.endsWith("-hell.png"));
                Arrays.sort(f);
                hell.addAll(Arrays.asList(f));
            }
            List<BufferedImage[]> rows = new ArrayList<>();
            for (File h : hell) rows.add(new BufferedImage[] {
                crop(h), crop(new File(in, h.getName().replace("-hell.png", "-dunkel.png")))});
            boolean feld = bogen[0].contains("feld");
            int cols = feld ? 1 : 2, w = 480, head = 26, gap = 12;
            int cellW = 2 * w + gap;
            int n = rows.size(), perCol = (n + cols - 1) / cols;
            int rowH = rows.stream().mapToInt(r -> r[0].getHeight()).max().orElse(1) + head + gap;
            BufferedImage sheet = new BufferedImage(cols * cellW + (cols + 1) * gap, perCol * rowH + gap, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = sheet.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(0x80, 0x88, 0x90));
            g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
            g.setFont(new Font("SansSerif", Font.BOLD, 17));
            for (int i = 0; i < n; i++) {
                int x = gap + (i / perCol) * (cellW + gap), y = gap + (i % perCol) * rowH;
                String name = hell.get(i).getName();
                g.setColor(Color.WHITE);
                g.drawString(name.substring(0, 3) + "  " + TITEL.getOrDefault(name.substring(0, 3), "")
                    + (name.contains("-klein-hell") ? " (klein)" : name.contains("-gross-hell") && name.startsWith("B17") ? " (groß)" : "")
                    + "   hell | dunkel", x, y + 18);
                g.drawImage(rows.get(i)[0], x, y + head, null);
                g.drawImage(rows.get(i)[1], x + w + gap, y + head, null);
            }
            g.dispose();
            ImageIO.write(sheet, "png", new File(out, bogen[0] + ".png"));
        }
    }

    /** Feld-Bilder: nur Beschriftung und Feld; sonst das ganze Bild ohne Statusleiste. */
    static BufferedImage crop(File f) throws Exception {
        BufferedImage i = ImageIO.read(f);
        String n = f.getName();
        boolean feld = n.contains("-feld-");
        boolean big = n.startsWith("B14") || n.startsWith("B15") || n.startsWith("B11-feld-gurt-weg-h") || n.startsWith("B11-feld-gurt-weg-d")
            || n.contains("knapp-gross");
        return feld ? i.getSubimage(0, 50, 480, big ? 436 : 236) : i.getSubimage(0, 40, 480, 760);
    }
}

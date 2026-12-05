package com.luminaread.ui;

import com.luminaread.model.Book;
import com.luminaread.util.WeightedCache;

import javax.swing.BorderFactory;
import javax.swing.JComboBox;
import javax.swing.JCheckBox;
import javax.swing.ImageIcon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JProgressBar;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.UIManager;
import javax.swing.text.JTextComponent;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

public final class ModernUiFactory {
    static JLabel plainTextLabel(String text) {
        JLabel label = new JLabel();
        label.putClientProperty("html.disable", Boolean.TRUE);
        label.setText(text);
        return label;
    }

    static void styleComboBox(JComboBox<?> combo, ThemePalette theme) {
        ControlStyle.combo(combo, theme);
    }

    static void styleProgressBar(JProgressBar bar, ThemePalette theme) {
        ControlStyle.progress(bar, theme);
    }

    static void styleScrollPane(JScrollPane pane, ThemePalette theme) {
        ControlStyle.scroll(pane, theme);
    }

    static void styleSlider(JSlider slider, ThemePalette theme) {
        ControlStyle.slider(slider, theme);
    }

    static void styleCheckBox(JCheckBox check, ThemePalette theme) {
        ControlStyle.choice(check, theme);
    }

    static void styleRadioButton(JRadioButton radio, ThemePalette theme) {
        ControlStyle.choice(radio, theme);
    }

    private static final WeightedCache<CoverSize, Cover> COVER_CACHE = new WeightedCache<>(256, 8L * 1024 * 1024);

    private static final byte[] NO_COVER = new byte[0];

    private record CoverSize(String bookId, int width, int height) {}

    private record Cover(WeakReference<byte[]> source, String title, String author, String format, ImageIcon icon) {
        boolean matches(byte[] bytes, Book book) {
            return source.refersTo(bytes) && title.equals(book.getTitle())
                    && author.equals(book.getAuthor()) && format.equals(book.getFormat());
        }
    }
    private static final Font UI_FONT = detectUiFont();
    private static final String SERIF_FONT_FAMILY = detectBestSerifFontFamily();

    private ModernUiFactory() {}

    private static Font detectUiFont() {
        Font font = UIManager.getLookAndFeelDefaults().getFont("Label.font");
        return font != null && font.canDisplayUpTo("Съешь ещё этих мягких французских булок") == -1
                ? font : new Font(Font.SANS_SERIF, Font.PLAIN, 13);
    }

    private static String detectBestSerifFontFamily() {
        try {
            if (!GraphicsEnvironment.isHeadless()) {
                String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT);
                Set<String> set = new HashSet<>(Arrays.asList(available));
                String[] preferred = {"Georgia", "Palatino", "Times New Roman", "DejaVu Serif", "Serif"};
                for (String candidate : preferred) {
                    if (set.contains(candidate)) {
                        return candidate;
                    }
                }
            }
        } catch (Exception | LinkageError ex) {
            logFallback("Не удалось определить шрифт с засечками", ex);
        }
        return "Serif";
    }

    public static String resolveFontFamily(String preferredName, String fallbackLogicalName) {
        try {
            if (GraphicsEnvironment.isHeadless()) {
                return fallbackLogicalName;
            }
            String[] available = GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames(Locale.ROOT);
            for (String font : available) {
                if (font.equalsIgnoreCase(preferredName)) {
                    return font;
                }
            }
        } catch (Exception | LinkageError ex) {
            logFallback("Не удалось выбрать шрифт", ex);
        }
        return fallbackLogicalName;
    }

    public static String getUiFontFamily() {
        return UI_FONT.getFamily();
    }

    public static String getSerifFontFamily() {
        return SERIF_FONT_FAMILY;
    }

    public static Font uiFont(int style, int size) {
        return UI_FONT.deriveFont(style, (float) size);
    }

    public static Font serifFont(int style, int size) {
        return new Font(SERIF_FONT_FAMILY, style, size);
    }

    public static void installGlobalUiFonts() {
        Font regular = uiFont(Font.PLAIN, 13);
        Font bold = uiFont(Font.BOLD, 13);
        var keys = UIManager.getDefaults().keys();
        while (keys.hasMoreElements()) {
            Object key = keys.nextElement();
            Object value = UIManager.get(key);
            if (value instanceof javax.swing.plaf.FontUIResource) {
                String keyStr = key.toString().toLowerCase(Locale.ROOT);
                UIManager.put(key, new javax.swing.plaf.FontUIResource(
                        keyStr.contains("title") || keyStr.contains("bold") ? bold : regular));
            }
        }
    }

    public static void enableHighQualityRendering(Graphics2D g2) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g2.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
    }

    public static JButton createPrimaryButton(String text, ThemePalette theme) {
        JButton btn = new JButton(text);
        btn.setFont(uiFont(Font.BOLD, 13));
        btn.setAlignmentX(Component.LEFT_ALIGNMENT);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        stylePrimaryButton(btn, theme);
        return btn;
    }

    public static JButton createFlatButton(String text, ThemePalette theme) {
        JButton btn = new JButton(text);
        btn.setFont(uiFont(Font.PLAIN, 13));
        btn.setAlignmentX(Component.LEFT_ALIGNMENT);
        btn.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        styleFlatButton(btn, theme);
        return btn;
    }

    static void styleFlatButton(JButton button, ThemePalette theme) {
        ControlStyle.button(button, theme, false);
    }

    static void stylePrimaryButton(JButton button, ThemePalette theme) {
        ControlStyle.button(button, theme, true);
    }

    public static void styleTextField(JTextField field, ThemePalette theme) {
        field.setFont(uiFont(Font.PLAIN, 13));
        field.setBackground(theme.getCardBackground());
        styleTextColors(field, theme);
        field.setBorder(BorderFactory.createCompoundBorder(
                FocusCue.border(theme.getControlBorder(), theme.getTextPrimary()),
                BorderFactory.createEmptyBorder(5, 9, 5, 9)
        ));
    }

    static void styleTextColors(JTextComponent text, ThemePalette theme) {
        text.setForeground(theme.getTextPrimary());
        text.setCaretColor(theme.getTextPrimary());
        text.setSelectionColor(theme.getAccent());
        text.setSelectedTextColor(theme.getTextOnAccent());
        text.setDisabledTextColor(theme.getTextSecondary());
    }

    static JScrollPane dialogText(String message, int rows, int columns, ThemePalette theme) {
        var text = new JTextArea(message, rows, columns);
        text.setFont(uiFont(Font.PLAIN, 13));
        text.setBackground(theme.getCardBackground());
        styleTextColors(text, theme);
        text.setBorder(BorderFactory.createEmptyBorder(5, 8, 5, 8));
        text.setEditable(false);
        text.setLineWrap(true);
        text.setWrapStyleWord(true);
        text.setCaretPosition(0);

        var scroll = new JScrollPane(text);
        scroll.getViewport().setBackground(theme.getCardBackground());
        scroll.setBorder(FocusCue.border(theme.getControlBorder(), theme.getTextPrimary(), text));
        styleScrollPane(scroll, theme);
        return scroll;
    }

    public static ImageIcon getOrCreateBookCoverIcon(Book book, int width, int height) {
        var key = new CoverSize(book.getId(), width, height);
        byte[] source = Objects.requireNonNullElse(book.getCoverImage(), NO_COVER);
        Cover cached = COVER_CACHE.get(key);
        if (cached != null && cached.matches(source, book)) return cached.icon();

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        enableHighQualityRendering(g2);

        boolean renderedEmbedded = false;
        if (source.length > 0) {
            try {
                BufferedImage rawCover = BookCoverDecoder.decode(source);
                if (rawCover != null) {
                    g2.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    g2.drawImage(rawCover, 0, 0, width, height, null);
                    renderedEmbedded = true;
                }
            } catch (Exception ex) {
                logFallback("Не удалось прочитать обложку книги", ex);
            }
        }

        if (!renderedEmbedded) {
            renderProceduralCover(g2, book, width, height);
        }

        g2.setColor(new Color(255, 255, 255, 45));
        g2.setStroke(new BasicStroke(1f));
        g2.drawRoundRect(0, 0, width - 1, height - 1, 10, 10);
        g2.dispose();

        ImageIcon icon = new ImageIcon(img);
        COVER_CACHE.put(key, new Cover(new WeakReference<>(source), book.getTitle(), book.getAuthor(),
                book.getFormat(), icon), (long) width * height * Integer.BYTES);
        return icon;
    }

    private static void logFallback(String message, Throwable error) {
        java.util.logging.Logger.getLogger(ModernUiFactory.class.getName())
                .log(java.util.logging.Level.FINE, message, error);
    }

    private static void renderProceduralCover(Graphics2D g2, Book book, int width, int height) {
        int hash = Math.abs((book.getTitle() + book.getAuthor()).hashCode());
        Color[][] palettes = {
                {new Color(0x1E293B), new Color(0x334155)},
                {new Color(0x312E81), new Color(0x4338CA)},
                {new Color(0x14532D), new Color(0x166534)},
                {new Color(0x4C1D95), new Color(0x6D28D9)},
                {new Color(0x7C2D12), new Color(0x9A3412)},
                {new Color(0x134E4A), new Color(0x0F766E)},
                {new Color(0x3F2E21), new Color(0x5C4033)}
        };
        Color[] pair = palettes[hash % palettes.length];

        g2.setPaint(new GradientPaint(0, 0, pair[0], width, height, pair[1]));
        g2.fillRoundRect(0, 0, width, height, 10, 10);

        g2.setColor(new Color(0, 0, 0, 55));
        g2.fillRect(0, 0, 10, height);

        String fmt = book.getFormat();
        g2.setFont(uiFont(Font.BOLD, 10));
        FontMetrics fmBadge = g2.getFontMetrics();
        int bw = fmBadge.stringWidth(fmt) + 12;
        g2.setColor(new Color(255, 255, 255, 38));
        g2.fillRoundRect(width - bw - 8, 8, bw, 18, 6, 6);
        g2.setColor(Color.WHITE);
        g2.drawString(fmt, width - bw - 2, 21);

        g2.setFont(serifFont(Font.BOLD, 13));
        g2.setColor(Color.WHITE);
        drawWrappedText(g2, book.getTitle(), 16, 42, width - 26, 4);

        g2.setFont(uiFont(Font.BOLD, 11));
        g2.setColor(new Color(225, 230, 240));
        drawWrappedText(g2, book.getAuthor(), 16, height - 34, width - 26, 2);
    }

    private static void drawWrappedText(Graphics2D g2, String text, int x, int startY, int maxWidth, int maxLines) {
        if (text == null || text.isBlank()) return;
        FontMetrics fm = g2.getFontMetrics();
        String[] words = text.split("\\s+");
        StringBuilder line = new StringBuilder();
        int y = startY;
        int linesDrawn = 0;

        for (String w : words) {
            String test = line.isEmpty() ? w : (line + " " + w);
            if (fm.stringWidth(test) > maxWidth && !line.isEmpty()) {
                g2.drawString(line.toString(), x, y);
                line = new StringBuilder(w);
                y += fm.getHeight();
                linesDrawn++;
                if (linesDrawn >= maxLines - 1) break;
            } else {
                line = new StringBuilder(test);
            }
        }
        if (!line.isEmpty() && linesDrawn < maxLines) {
            String last = line.toString();
            if (fm.stringWidth(last) > maxWidth && last.length() > 8) {
                last = last.substring(0, Math.min(last.length(), 14)) + "...";
            }
            g2.drawString(last, x, y);
        }
    }
}

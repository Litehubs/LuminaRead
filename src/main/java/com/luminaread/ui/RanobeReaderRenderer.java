package com.luminaread.ui;

import javax.swing.JEditorPane;
import javax.swing.JScrollPane;
import javax.swing.text.BadLocationException;
import javax.swing.text.DefaultCaret;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLDocument;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.StyleSheet;
import java.awt.Color;
import java.awt.Font;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;

/** Renders a chapter into the reader with the selected typography and colors. */
final class RanobeReaderRenderer {
    private RanobeReaderRenderer() {}

    static void render(JEditorPane textEditorPane, JScrollPane readerScrollPane, String bodyInnerHtml,
                       Color bg, Color fg, Color acc, String fontFamily, int fontSize,
                       double lineHeight, int textBlockWidth, boolean justifyText) {
        HTMLEditorKit kit = new ReaderHtmlKit();
        StyleSheet styleSheet = kit.getStyleSheet();

        String bgHex = toHex(bg);
        String textHex = toHex(fg);
        String accHex = toHex(acc);
        String alignCss = justifyText ? "justify" : "left";

        int vpWidth = (readerScrollPane != null && readerScrollPane.getViewport().getWidth() > 0)
                ? readerScrollPane.getViewport().getWidth()
                : 900;
        int hMargin = (vpWidth > textBlockWidth) ? Math.max(28, (vpWidth - textBlockWidth) / 2) : 28;

        styleSheet.addRule("body { "
                + "background-color: " + bgHex + "; "
                + "color: " + textHex + "; "
                + "font-family: '" + fontFamily + "', Georgia, serif; "
                + "font-size: " + fontSize + "pt; "
                + "line-height: " + lineHeight + "; "
                + "text-align: " + alignCss + "; "
                + "margin-top: 14px; "
                + "margin-bottom: 30px; "
                + "margin-left: " + hMargin + "px; "
                + "margin-right: " + hMargin + "px; "
                + "}");
        styleSheet.addRule("body, p, div, span, li, blockquote, b, i, em, strong, font { color: " + textHex + "; }");
        styleSheet.addRule("p { margin-top: 0px; margin-bottom: 14px; text-indent: 1.8em; text-align: " + alignCss + "; color: " + textHex + "; }");
        styleSheet.addRule("h1, h2, h3, h4 { color: " + accHex + "; text-align: center; margin-top: 20px; margin-bottom: 14px; }");
        styleSheet.addRule("a { color: " + accHex + "; text-decoration: underline; }");
        styleSheet.addRule("blockquote { border-left: 3px solid " + accHex + "; margin-left: 14px; padding-left: 12px; font-style: italic; color: " + textHex + "; }");
        styleSheet.addRule("img { max-width: 100%; height: auto; border-radius: 8px; margin: 12px 0; }");

        textEditorPane.setEditorKit(kit);
        textEditorPane.setBackground(bg);
        textEditorPane.setForeground(fg);
        textEditorPane.setCaretColor(fg);
        textEditorPane.setSelectionColor(acc);
        textEditorPane.setSelectedTextColor(UiColors.contrastingText(acc));
        textEditorPane.setFont(new Font(fontFamily, Font.PLAIN, fontSize));
        readerScrollPane.getViewport().setBackground(bg);
        readerScrollPane.setBackground(bg);

        String cleanHtml = bodyInnerHtml != null ? bodyInnerHtml : "";
        cleanHtml = cleanHtml.replaceAll("(?i)color\\s*:\\s*(#[0-9a-f]{3,6}|black|#[0-9a-f]{6}|rgba?\\([^)]+\\));?", "")
                             .replaceAll("(?i)\\s*color\\s*=\\s*['\"]?(#[0-9a-f]{3,6}|black|#[0-9a-f]{6})['\"]?", "");

        textEditorPane.setText("<html><body>" + cleanHtml + "</body></html>");
        if (textEditorPane.getCaret() instanceof DefaultCaret) {
            ((DefaultCaret) textEditorPane.getCaret()).setUpdatePolicy(DefaultCaret.NEVER_UPDATE);
        }
        textEditorPane.setCaretPosition(0);
    }

    /** Uses the reader's formatting allowlist without retaining any illustration references. */
    static String textOnlyHtml(String html) throws IOException, BadLocationException {
        if (html.length() > 2_000_000) throw new IOException("Текст главы превышает допустимый размер.");
        var kit = new ReaderHtmlKit();
        var document = (HTMLDocument) kit.createDefaultDocument();
        var reader = document.getReader(0);
        kit.getParser().parse(new StringReader(ReaderHtmlKit.pageHtml(html)), new HTMLEditorKit.ParserCallback() {
            @Override public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int offset) {
                if (tag != HTML.Tag.IMG) reader.handleStartTag(tag, attributes, offset);
            }

            @Override public void handleEndTag(HTML.Tag tag, int offset) {
                if (tag != HTML.Tag.IMG) reader.handleEndTag(tag, offset);
            }

            @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int offset) {
                if (tag != HTML.Tag.IMG) reader.handleSimpleTag(tag, attributes, offset);
            }

            @Override public void handleText(char[] text, int offset) {
                reader.handleText(text, offset);
            }
        }, true);
        reader.flush();
        if (document.getText(0, document.getLength()).isBlank()) throw RanobeOfflineChapters.noText();
        var output = new StringWriter();
        kit.write(output, document, 0, document.getLength());
        String safe = output.toString();
        int body = safe.indexOf("<body");
        int content = safe.indexOf('>', body);
        int end = safe.lastIndexOf("</body>");
        if (body < 0 || content < 0 || end <= content) throw new IOException("Некорректный текст главы.");
        return safe.substring(content + 1, end).strip();
    }

    private static String toHex(Color color) {
        return String.format("#%02x%02x%02x", color.getRed(), color.getGreen(), color.getBlue());
    }
}

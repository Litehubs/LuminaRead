package com.luminaread.parser;

import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.parser.PdfTextLayer.Range;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;

/** Pairs PDFBox's reading order with crop-relative glyph geometry in an expendable process. */
final class PdfTextLayerWorker extends PDFTextStripper {
    private final DataOutputStream output;
    private final int pageCount;
    private final StringWriter text = new StringWriter();
    private final List<Range> ranges = new ArrayList<>();
    private long remainingTextBytes = PdfParser.MAX_EXTRACTED_TEXT_BYTES;
    private int remainingRanges = PdfTextLayer.MAX_RANGES;
    private int nextPage = 1;
    private double cropWidth;
    private double cropHeight;
    private int rotation;

    private PdfTextLayerWorker(DataOutputStream output, int pageCount) {
        this.output = output;
        this.pageCount = pageCount;
        setSortByPosition(true);
        setLineSeparator("\n");
        setPageEnd("");
    }

    public static void main(String[] args) throws IOException {
        var source = PdfWorkerProcess.readSource();
        PdfWorkerProcess.checkSource(source);
        int count = Integer.parseInt(args[0]);
        try (var document = Loader.loadPDF(source.toFile());
             var output = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)))) {
            if (count < 1 || count > PdfParser.MAX_PAGES || document.getNumberOfPages() != count) {
                throw new IOException("Недопустимое число страниц PDF");
            }
            boolean extractAllowed = document.getCurrentAccessPermission().canExtractContent();
            output.writeInt(count);
            output.writeBoolean(extractAllowed);
            var worker = new PdfTextLayerWorker(output, count);
            if (extractAllowed) worker.writeText(document, worker.text);
            worker.writeBlankPagesBefore(count + 1);
        }
    }

    @Override protected void startPage(PDPage page) throws IOException {
        int pageNumber = getCurrentPageNo();
        if (pageNumber < nextPage || pageNumber > pageCount) throw new IOException("Некорректный номер страницы PDF");
        writeBlankPagesBefore(pageNumber);
        var crop = page.getCropBox();
        cropWidth = crop.getWidth();
        cropHeight = crop.getHeight();
        rotation = page.getRotation();
    }

    @Override protected void endPage(PDPage page) throws IOException {
        byte[] bytes = text.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > remainingTextBytes) throw new IOException("Текст PDF превышает допустимый размер");
        output.writeInt(bytes.length);
        output.writeInt(ranges.size());
        output.write(bytes);
        for (var range : ranges) {
            var box = range.box();
            output.writeInt(range.start());
            output.writeInt(range.end());
            output.writeFloat((float) box.x());
            output.writeFloat((float) box.y());
            output.writeFloat((float) (box.x() + box.width()));
            output.writeFloat((float) (box.y() + box.height()));
        }
        remainingTextBytes -= bytes.length;
        text.getBuffer().setLength(0);
        ranges.clear();
        nextPage++;
    }

    @Override protected void writeString(String word, List<TextPosition> positions) throws IOException {
        int start = text.getBuffer().length();
        if ((long) start + word.length() > remainingTextBytes) {
            throw new IOException("Текст PDF превышает допустимый размер");
        }
        super.writeString(word, positions);
        if (word.isEmpty() || positions.isEmpty()) return;

        // The text may differ from the glyph sequence after PDFBox expands ligatures or reorders RTL text.
        int[] offsets = new int[positions.size() + 1];
        if (mapOffsets(word, positions, offsets, false)) {
            writeGlyphRanges(start, positions, offsets, false);
        } else if (mapOffsets(word, positions, offsets, true)) {
            writeGlyphRanges(start, positions, offsets, true);
        } else {
            addRange(start, start + word.length(), wordBox(positions));
        }
    }

    private static boolean mapOffsets(String word, List<TextPosition> positions, int[] offsets, boolean reverse) {
        int offset = 0;
        for (int i = 0; i < positions.size(); i++) {
            var position = positions.get(reverse ? positions.size() - i - 1 : i);
            String glyph = reverse ? position.getUnicode() : position.getVisuallyOrderedUnicode();
            if (!word.startsWith(glyph, offset)) {
                glyph = Normalizer.normalize(glyph, Normalizer.Form.NFKC).trim();
                if (!word.startsWith(glyph, offset)) return false;
            }
            offset += glyph.length();
            offsets[i + 1] = offset;
        }
        return offset == word.length();
    }

    private void writeGlyphRanges(int start, List<TextPosition> positions, int[] offsets, boolean reverse)
            throws IOException {
        for (int i = 0; i < positions.size(); i++) {
            if (offsets[i] == offsets[i + 1]) continue;
            var position = positions.get(reverse ? positions.size() - i - 1 : i);
            addRange(start + offsets[i], start + offsets[i + 1], glyphBox(position));
        }
    }

    private void addRange(int start, int end, Box box) throws IOException {
        if (box == null) return;
        if (remainingRanges == 0) throw new IOException("Текстовый слой PDF превышает допустимый размер");
        ranges.add(new Range(start, end, box));
        remainingRanges--;
    }

    private void writeBlankPagesBefore(int pageNumber) throws IOException {
        // PDFBox skips pages without a content stream, including trailing empty pages.
        while (nextPage < pageNumber) {
            output.writeInt(0);
            output.writeInt(0);
            nextPage++;
        }
    }

    private Box wordBox(List<TextPosition> positions) {
        double left = 1;
        double top = 1;
        double right = 0;
        double bottom = 0;
        for (var position : positions) {
            var box = glyphBox(position);
            if (box == null) continue;
            left = Math.min(left, box.x());
            top = Math.min(top, box.y());
            right = Math.max(right, box.x() + box.width());
            bottom = Math.max(bottom, box.y() + box.height());
        }
        return clippedBox(left, top, right, bottom);
    }

    private Box glyphBox(TextPosition position) {
        if (!Double.isFinite(cropWidth) || !Double.isFinite(cropHeight) || cropWidth <= 0 || cropHeight <= 0) return null;

        // The text matrix and baseline endpoint are already translated to the crop-box origin.
        var matrix = position.getTextMatrix();
        double x = matrix.getTranslateX();
        double y = matrix.getTranslateY();
        double endX = position.getEndX();
        double endY = position.getEndY();
        double em = matrix.getScalingFactorY();
        if (!Double.isFinite(em) || em <= 0) return null;
        double upX = matrix.getShearX() / em;
        double upY = matrix.getScaleY() / em;
        // Include descenders and use the PDFBox height, with a font-size floor for short glyph metrics.
        double rise = Math.max(position.getHeight(), em * 0.8);
        double fall = em * 0.2;
        double minX = Math.min(x, endX) + Math.min(upX * rise, -upX * fall);
        double minY = Math.min(y, endY) + Math.min(upY * rise, -upY * fall);
        double maxX = Math.max(x, endX) + Math.max(upX * rise, -upX * fall);
        double maxY = Math.max(y, endY) + Math.max(upY * rise, -upY * fall);

        double x1 = minX / cropWidth;
        double x2 = maxX / cropWidth;
        double y1 = minY / cropHeight;
        double y2 = maxY / cropHeight;
        return switch (rotation) {
            case 90 -> clippedBox(y1, x1, y2, x2);
            case 180 -> clippedBox(1 - x2, y1, 1 - x1, y2);
            case 270 -> clippedBox(1 - y2, 1 - x2, 1 - y1, 1 - x1);
            default -> clippedBox(x1, 1 - y2, x2, 1 - y1);
        };
    }

    private static Box clippedBox(double left, double top, double right, double bottom) {
        if (!Double.isFinite(left) || !Double.isFinite(top) || !Double.isFinite(right) || !Double.isFinite(bottom)) {
            return null;
        }
        // Round endpoints to wire precision before checking that the visible area is nonempty.
        double x1 = (float) Math.max(0, left);
        double y1 = (float) Math.max(0, top);
        double x2 = (float) Math.min(1, right);
        double y2 = (float) Math.min(1, bottom);
        return x1 < x2 && y1 < y2 ? new Box(x1, y1, x2 - x1, y2 - y1) : null;
    }
}

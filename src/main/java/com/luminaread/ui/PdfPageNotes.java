package com.luminaread.ui;

import com.luminaread.model.Highlight;
import com.luminaread.model.PdfNoteAnchor;
import com.luminaread.parser.PdfTextLayer.Box;
import com.luminaread.parser.PdfTextLayer.Page;
import com.luminaread.service.PdfSource;

import java.awt.Color;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Verifies a PDF revision and keeps its saved markers ready for either page view. */
final class PdfPageNotes {
    private static final Logger LOG = Logger.getLogger(PdfPageNotes.class.getName());
    private static final int MARKER_ALPHA = 112;

    private final Runnable repaint;
    private final BiConsumer<Integer, Box> reveal;
    private final Consumer<String> status;
    private final LatestSwingRequest<Layer> request = new LatestSwingRequest<>();
    private PdfSource.Session source;
    private int pageCount;
    private Map<Integer, List<Marker>> markers = Map.of();
    private String fingerprint;

    PdfPageNotes(Runnable repaint, BiConsumer<Integer, Box> reveal, Consumer<String> status) {
        this.repaint = repaint;
        this.reveal = reveal;
        this.status = status;
    }

    void open(PdfSource.Session source, int pages) {
        this.source = source;
        pageCount = pages;
    }

    void close() {
        request.cancel();
        source = null;
        fingerprint = null;
        markers = Map.of();
        status.accept("");
    }

    void show(List<Highlight> notes, PdfNoteAnchor target) {
        if (source == null) return;
        List<Highlight> pdfNotes = notes.stream().filter(note -> note.getPdfAnchor() != null).toList();
        if (pdfNotes.isEmpty() && target == null) {
            request.cancel();
            markers = Map.of();
            status.accept("");
            repaint.run();
            return;
        }

        PdfSource.Session file = source;
        int pages = pageCount;
        String last = fingerprint;
        request.start(() -> layer(file, pages, last, pdfNotes, target), result -> {
            fingerprint = result.fingerprint();
            markers = result.markers();
            repaint.run();
            status.accept(result.missingTarget() ? "Выделение сохранено для другой версии PDF." : "");
            if (result.destination() != null) reveal.accept(target.page(), result.destination());
        }, ex -> {
            LOG.log(Level.WARNING, "Не удалось открыть выделения PDF", ex);
            markers = Map.of();
            fingerprint = null;
            repaint.run();
            status.accept(ex instanceof PdfSource.Changed ? ex.getMessage()
                    : "Не удалось проверить версию PDF для заметок.");
        });
    }

    void paint(Graphics g, int page, Rectangle sheet) {
        List<Marker> onPage = markers.get(page);
        if (onPage == null) return;
        for (Marker marker : onPage) PdfTextTools.paintBoxes(g, sheet, marker.boxes(), marker.color());
    }

    private static Layer layer(PdfSource.Session file, int pages, String last, List<Highlight> notes, PdfNoteAnchor target)
            throws IOException, InterruptedException {
        String current = verifyFingerprint(file, last);
        var markers = new HashMap<Integer, List<Marker>>();
        for (Highlight note : notes) {
            if (Thread.interrupted()) throw new InterruptedException();
            PdfNoteAnchor anchor = note.getPdfAnchor();
            if (matches(anchor, current, pages)) {
                Color color = Color.decode(note.getColorHex());
                Color fill = new Color(color.getRed(), color.getGreen(), color.getBlue(), MARKER_ALPHA);
                markers.computeIfAbsent(anchor.page(), ignored -> new ArrayList<>())
                        .add(new Marker(boxes(anchor), fill));
            }
        }
        boolean missingTarget = target != null && !matches(target, current, pages);
        Box destination = target == null || missingTarget ? null : boxes(target).get(0);
        return new Layer(current, markers, destination, missingTarget);
    }

    private static String verifyFingerprint(PdfSource.Session file, String last) throws IOException {
        PdfSource source = file.verify();
        if (last == null) return source.fingerprint();
        source.verifyForCache(last);
        return last;
    }

    private static boolean matches(PdfNoteAnchor anchor, String fingerprint, int pages) {
        return anchor.page() < pages && anchor.fingerprint().equals(fingerprint);
    }

    private static List<Box> boxes(PdfNoteAnchor anchor) {
        double[] bounds = anchor.boxes();
        var boxes = new ArrayList<Box>(bounds.length / 4);
        for (int i = 0; i < bounds.length; i += 4) {
            boxes.add(new Box(bounds[i], bounds[i + 1], bounds[i + 2], bounds[i + 3]));
        }
        return boxes;
    }

    static PdfNoteAnchor anchor(int page, String fingerprint, Page text, PdfTextSelection.Range selected) {
        var glyphs = PdfTextSelection.overlappingRanges(text, selected);
        if (glyphs.isEmpty()) throw new IllegalArgumentException("Выделите текст на странице PDF.");
        var lines = new ArrayList<Box>();
        var previous = glyphs.get(0);
        Box line = previous.box();
        for (int i = 1; i < glyphs.size(); i++) {
            var next = glyphs.get(i);
            if (sameLine(text.text(), previous.end(), next.start()) && neighbors(previous.box(), next.box())) {
                line = union(line, next.box());
            }
            else {
                lines.add(line);
                if (lines.size() == PdfNoteAnchor.MAX_BOXES) {
                    throw new IllegalArgumentException("Выделите фрагмент поменьше.");
                }
                line = next.box();
            }
            previous = next;
        }
        lines.add(line);
        double[] areas = new double[lines.size() * 4];
        int i = 0;
        for (Box box : lines) {
            areas[i++] = box.x();
            areas[i++] = box.y();
            areas[i++] = box.width();
            areas[i++] = box.height();
        }
        return new PdfNoteAnchor(page, fingerprint, areas);
    }

    private static boolean sameLine(String text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (text.charAt(i) == '\n' || text.charAt(i) == '\r') return false;
        }
        return true;
    }

    private static boolean neighbors(Box a, Box b) {
        double x = overlap(a.x(), a.width(), b.x(), b.width());
        double y = overlap(a.y(), a.height(), b.y(), b.height());
        return y >= 0.6 * Math.min(a.height(), b.height()) && x >= -0.5 * Math.max(a.width(), b.width())
                || x >= 0.6 * Math.min(a.width(), b.width()) && y >= -0.5 * Math.max(a.height(), b.height());
    }

    private static double overlap(double a, double aSize, double b, double bSize) {
        return Math.min(a + aSize, b + bSize) - Math.max(a, b);
    }

    private static Box union(Box a, Box b) {
        double left = Math.min(a.x(), b.x());
        double top = Math.min(a.y(), b.y());
        double width = Math.max(a.x() + a.width(), b.x() + b.width()) - left;
        double height = Math.max(a.y() + a.height(), b.y() + b.height()) - top;
        return new Box(left, top, Math.min(width, 1 - left), Math.min(height, 1 - top));
    }

    private record Marker(List<Box> boxes, Color color) {}
    private record Layer(String fingerprint, Map<Integer, List<Marker>> markers, Box destination, boolean missingTarget) {}
}

package com.luminaread.ui;

import com.luminaread.parser.PdfTextLayer;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;

/** Searches and selects page text in its original UTF-16 offsets. */
final class PdfTextSelection {
    record Range(int start, int end) {}

    private PdfTextSelection() {}

    static Pattern query(String input) {
        return ReaderTextSearch.query(input);
    }

    static List<Range> find(PdfTextLayer.Page page, Pattern query, int limit) {
        if (limit <= 0 || query.pattern().isEmpty() || page.text().isEmpty()) return List.of();
        String source = page.text();
        var normalized = new StringBuilder(source.length());
        var offsets = new int[source.length()];
        int space = -1;
        for (int index = 0; index < source.length(); index++) {
            if ((index & 4095) == 0) checkCancelled();
            char character = source.charAt(index);
            if (ReaderAnchors.isWhitespace(character)) {
                if (space < 0 && !normalized.isEmpty()) space = index;
                continue;
            }
            if (space >= 0) {
                offsets[normalized.length()] = space;
                normalized.append(' ');
                space = -1;
            }
            offsets[normalized.length()] = index;
            normalized.append(character);
        }

        var matches = new ArrayList<Range>();
        var matcher = query.matcher(normalized);
        while (matches.size() < limit && matcher.find()) {
            checkCancelled();
            matches.add(new Range(offsets[matcher.start()], offsets[matcher.end() - 1] + 1));
        }
        return List.copyOf(matches);
    }

    /** Finds the insertion position nearest to a point in normalized page coordinates. */
    static int caret(PdfTextLayer.Page page, double x, double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) return -1;
        var ranges = page.ranges();
        if (ranges.isEmpty()) return -1;

        Direction direction = firstDirection(page);
        Direction nearestDirection = direction;
        PdfTextLayer.Range nearest = null;
        double nearestLine = Double.POSITIVE_INFINITY;
        double nearestAlongLine = Double.POSITIVE_INFINITY;
        for (int i = 0; i < ranges.size(); i++) {
            var range = ranges.get(i);
            if (i + 1 < ranges.size()) {
                Direction next = directionBetween(page.text(), range, ranges.get(i + 1));
                if (next != null) direction = next;
            }
            var box = range.box();
            double distanceY = distance(y, box.y(), box.height());
            double distanceX = distance(x, box.x(), box.width());
            double line = direction.vertical() ? distanceX : distanceY;
            double alongLine = direction.vertical() ? distanceY : distanceX;
            if (line < nearestLine || line == nearestLine && alongLine < nearestAlongLine) {
                nearest = range;
                nearestDirection = direction;
                nearestLine = line;
                nearestAlongLine = alongLine;
            }
        }
        if (nearest == null) return -1;
        var box = nearest.box();
        double offset = nearestDirection.vertical() ? y - (box.y() + box.height() / 2)
                : x - (box.x() + box.width() / 2);
        boolean beforeCenter = nearestDirection.reversed() ? offset > 0 : offset < 0;
        return beforeCenter ? nearest.start() : nearest.end();
    }

    private static Direction firstDirection(PdfTextLayer.Page page) {
        var ranges = page.ranges();
        for (int i = 1; i < ranges.size(); i++) {
            Direction direction = directionBetween(page.text(), ranges.get(i - 1), ranges.get(i));
            if (direction != null) return direction;
        }
        return Direction.RIGHT;
    }

    /** Infers direction from consecutive ranges in the same visual line. */
    private static Direction directionBetween(String text, PdfTextLayer.Range first, PdfTextLayer.Range second) {
        for (int offset = first.end(); offset < second.start(); offset++) {
            char character = text.charAt(offset);
            if (character == '\n' || character == '\r') return null;
        }
        var from = first.box();
        var to = second.box();
        double dx = to.x() + to.width() / 2 - (from.x() + from.width() / 2);
        double dy = to.y() + to.height() / 2 - (from.y() + from.height() / 2);
        boolean horizontal = dx != 0 && Math.abs(dy) < (from.height() + to.height()) / 2;
        boolean vertical = dy != 0 && Math.abs(dx) < (from.width() + to.width()) / 2;
        if (horizontal && (!vertical || Math.abs(dx) / (from.width() + to.width())
                >= Math.abs(dy) / (from.height() + to.height()))) {
            return dx > 0 ? Direction.RIGHT : Direction.LEFT;
        }
        if (vertical) return dy > 0 ? Direction.DOWN : Direction.UP;
        return null;
    }

    private static double distance(double point, double start, double span) {
        return Math.max(0, Math.max(start - point, point - (start + span)));
    }

    static Range between(int anchor, int caret) {
        if (anchor < 0 || caret < 0 || anchor == caret) return null;
        return new Range(Math.min(anchor, caret), Math.max(anchor, caret));
    }

    static List<PdfTextLayer.Box> boxes(PdfTextLayer.Page page, Range selection) {
        return overlappingRanges(page, selection).stream().map(PdfTextLayer.Range::box).toList();
    }

    static List<PdfTextLayer.Range> overlappingRanges(PdfTextLayer.Page page, Range selection) {
        if (selection == null) return List.of();
        var ranges = page.ranges();
        int start = 0;
        int end = ranges.size();
        while (start < end) {
            int middle = (start + end) >>> 1;
            if (ranges.get(middle).end() <= selection.start()) start = middle + 1;
            else end = middle;
        }

        int stop = start;
        while (stop < ranges.size() && ranges.get(stop).start() < selection.end()) stop++;
        return ranges.subList(start, stop);
    }

    static String text(PdfTextLayer.Page page, Range selection) {
        return selection == null ? "" : page.text().substring(selection.start(), selection.end());
    }

    private static void checkCancelled() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private enum Direction {
        RIGHT, LEFT, DOWN, UP;

        boolean vertical() { return this == DOWN || this == UP; }
        boolean reversed() { return this == LEFT || this == UP; }
    }
}

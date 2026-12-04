package com.luminaread.model;

import java.io.Serializable;
import java.util.Arrays;
import java.util.Objects;
import java.util.regex.Pattern;

/** A zero-based page and normalized rectangles in its displayed orientation. */
public record PdfNoteAnchor(int page, String fingerprint, double[] boxes) implements Serializable {
    private static final long serialVersionUID = 1L;
    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");
    public static final int MAX_BOXES = 512;

    public PdfNoteAnchor {
        if (page < 0 || page == Integer.MAX_VALUE || fingerprint == null || !SHA256.matcher(fingerprint).matches()
                || boxes == null || boxes.length == 0 || boxes.length > MAX_BOXES * 4 || boxes.length % 4 != 0) {
            throw new IllegalArgumentException("Некорректная привязка заметки PDF.");
        }
        boxes = boxes.clone();
        for (int i = 0; i < boxes.length; i += 4) {
            double x = boxes[i];
            double y = boxes[i + 1];
            double width = boxes[i + 2];
            double height = boxes[i + 3];
            if (!(x >= 0 && y >= 0 && width > 0 && height > 0 && x + width <= 1 && y + height <= 1)) {
                throw new IllegalArgumentException("Некорректный прямоугольник заметки PDF.");
            }
        }
    }

    @Override public double[] boxes() {
        return boxes.clone();
    }

    @Override public boolean equals(Object other) {
        return other instanceof PdfNoteAnchor anchor && page == anchor.page
                && fingerprint.equals(anchor.fingerprint) && Arrays.equals(boxes, anchor.boxes);
    }

    @Override public int hashCode() {
        return 31 * Objects.hash(page, fingerprint) + Arrays.hashCode(boxes);
    }
}

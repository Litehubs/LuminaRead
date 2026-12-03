package com.luminaread.ui;

import com.luminaread.parser.PdfPages.PageSize;

import java.awt.Dimension;
import java.awt.Rectangle;
import java.util.Arrays;
import java.util.List;

/** Geometry for the entire strip, independent of which pages have been rendered. */
final class PdfStripLayout {
    static final int GAP = 16;
    private static final int MAX_EDGE = 8192;

    private final int[] tops;
    private final Dimension[] sheets;
    private final Dimension size;

    PdfStripLayout(List<PageSize> pages, int width, int height, boolean fitPage, double zoom) {
        tops = new int[pages.size()];
        sheets = new Dimension[pages.size()];
        int top = GAP;
        int widest = 0;
        for (int page = 0; page < pages.size(); page++) {
            PageSize paper = pages.get(page);
            double factor = fitPage ? Math.min(width / paper.width(), height / paper.height())
                    : width / paper.width() * zoom;
            factor = Math.min(factor, MAX_EDGE / Math.max(paper.width(), paper.height()));
            var sheet = new Dimension(Math.max(1, (int) (paper.width() * factor)),
                    Math.max(1, (int) (paper.height() * factor)));
            tops[page] = top;
            sheets[page] = sheet;
            top += sheet.height + GAP;
            widest = Math.max(widest, sheet.width);
        }
        size = new Dimension(widest + 2 * GAP, top);
    }

    Dimension size() {
        return new Dimension(size);
    }

    Rectangle bounds(int page, int canvasWidth) {
        Dimension sheet = sheets[page];
        return new Rectangle((canvasWidth - sheet.width) / 2, tops[page], sheet.width, sheet.height);
    }

    int pageAt(int y) {
        int index = Arrays.binarySearch(tops, y);
        return index >= 0 ? index : Math.max(0, -index - 2);
    }
}

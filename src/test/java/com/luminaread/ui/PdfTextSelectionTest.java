package com.luminaread.ui;

import com.luminaread.parser.PdfTextLayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class PdfTextSelectionTest {
    @Test void searchesLiteralCyrillicPhrasesAcrossWhitespaceAndMapsOriginalOffsets() {
        String text = "\nКНИГА\u00a0 \nСТАРАЯ, книга\u0085старая";
        var page = new PdfTextLayer.Page(text, List.of());
        var query = PdfTextSelection.query("  книга\t   старая ");
        var matches = PdfTextSelection.find(page, query, 10);

        assertEquals(List.of("КНИГА\u00a0 \nСТАРАЯ", "книга\u0085старая"),
                matches.stream().map(match -> PdfTextSelection.text(page, match)).toList());
        assertEquals(List.of(matches.get(0)), PdfTextSelection.find(page, query, 1));
        assertEquals(List.of(), PdfTextSelection.find(page, query, 0));
        assertEquals(List.of(), PdfTextSelection.find(page, PdfTextSelection.query("\t\n\u00a0"), 10));
        assertEquals(List.of(), PdfTextSelection.find(page, PdfTextSelection.query(".*"), 10));
    }

    @Test void preservesSupplementaryCaseMatchesAndFindsBoxesForPartOfAGlyph() {
        String text = " \uD801\uDC00 fi";
        var letter = new PdfTextLayer.Box(.1, .2, .08, .04);
        var ligature = new PdfTextLayer.Box(.3, .2, .1, .04);
        var page = new PdfTextLayer.Page(text, List.of(
                new PdfTextLayer.Range(1, 3, letter), new PdfTextLayer.Range(4, 6, ligature)));

        var supplementary = PdfTextSelection.find(page, PdfTextSelection.query("\uD801\uDC28"), 1).get(0);
        assertEquals(new PdfTextSelection.Range(1, 3), supplementary);
        assertEquals(List.of(letter), PdfTextSelection.boxes(page, supplementary));
        var partialGlyph = PdfTextSelection.find(page, PdfTextSelection.query("I"), 1).get(0);
        assertEquals(new PdfTextSelection.Range(5, 6), partialGlyph);
        assertEquals(List.of(ligature), PdfTextSelection.boxes(page, partialGlyph));
        assertEquals(List.of(letter, ligature), PdfTextSelection.boxes(page, new PdfTextSelection.Range(2, 5)));
        assertEquals(List.of(), PdfTextSelection.boxes(page, new PdfTextSelection.Range(3, 4)));
    }

    @Test void reverseDragFavorsTheShorterLineAtThePointerAndKeepsTheLineBreak() {
        var ranges = new ArrayList<PdfTextLayer.Range>();
        for (int index = 0; index < 6; index++) {
            ranges.add(new PdfTextLayer.Range(index, index + 1,
                    new PdfTextLayer.Box(.1 + .12 * index, .2, .1, .04)));
        }
        ranges.add(new PdfTextLayer.Range(7, 8, new PdfTextLayer.Box(.1, .3, .1, .04)));
        var page = new PdfTextLayer.Page("Длинно\nЯ", ranges);

        int anchor = PdfTextSelection.caret(page, .79, .31);
        int caret = PdfTextSelection.caret(page, .16, .21);
        assertEquals(8, anchor);
        assertEquals(1, caret);
        var selection = PdfTextSelection.between(anchor, caret);
        assertEquals("линно\nЯ", PdfTextSelection.text(page, selection));
        assertEquals(ranges.subList(1, 7).stream().map(PdfTextLayer.Range::box).toList(),
                PdfTextSelection.boxes(page, selection));
        assertNull(PdfTextSelection.between(anchor, anchor));
    }

    @Test void caretUsesTheLeadingAndTrailingSidesInAllFourDirections() {
        var left = new PdfTextLayer.Box(.15, .3, .1, .08);
        var right = new PdfTextLayer.Box(.31, .3, .1, .08);
        var top = new PdfTextLayer.Box(.25, .2, .08, .08);
        var bottom = new PdfTextLayer.Box(.25, .34, .08, .08);

        var leftToRight = twoGlyphs(left, right);
        assertEquals(0, PdfTextSelection.caret(leftToRight, .16, .34));
        assertEquals(2, PdfTextSelection.caret(leftToRight, .40, .34));

        var rightToLeft = twoGlyphs(right, left);
        assertEquals(0, PdfTextSelection.caret(rightToLeft, .40, .34));
        assertEquals(2, PdfTextSelection.caret(rightToLeft, .16, .34));

        var topToBottom = twoGlyphs(top, bottom);
        assertEquals(0, PdfTextSelection.caret(topToBottom, .29, .21));
        assertEquals(2, PdfTextSelection.caret(topToBottom, .29, .41));

        var bottomToTop = twoGlyphs(bottom, top);
        assertEquals(0, PdfTextSelection.caret(bottomToTop, .29, .41));
        assertEquals(2, PdfTextSelection.caret(bottomToTop, .29, .21));
    }

    @Test void separatesVerticalLinesAndInheritsDirectionForASingleWordLine() {
        var page = new PdfTextLayer.Page("AB\nCD", List.of(
                new PdfTextLayer.Range(0, 1, new PdfTextLayer.Box(.2, .1, .06, .1)),
                new PdfTextLayer.Range(1, 2, new PdfTextLayer.Box(.2, .3, .06, .1)),
                new PdfTextLayer.Range(3, 5, new PdfTextLayer.Box(.5, .2, .06, .12))));

        assertEquals(1, PdfTextSelection.caret(page, .23, .24));
        assertEquals(3, PdfTextSelection.caret(page, .53, .23));
        assertEquals(5, PdfTextSelection.caret(page, .53, .29));
    }

    @Test void defaultsToLeftToRightWhenNoAdjacentRangeEstablishesDirection() {
        var page = new PdfTextLayer.Page("слово", List.of(
                new PdfTextLayer.Range(0, 5, new PdfTextLayer.Box(.2, .3, .2, .06))));

        assertEquals(0, PdfTextSelection.caret(page, .22, .33));
        assertEquals(5, PdfTextSelection.caret(page, .38, .33));
    }

    @Test void emptyPageHasNoCaretSelectionOrMatches() {
        var page = new PdfTextLayer.Page("", List.of());
        int caret = PdfTextSelection.caret(page, .5, .5);
        assertEquals(-1, caret);
        assertNull(PdfTextSelection.between(0, caret));
        assertEquals("", PdfTextSelection.text(page, null));
        assertEquals(List.of(), PdfTextSelection.boxes(page, null));
        assertEquals(List.of(), PdfTextSelection.find(page, PdfTextSelection.query("слово"), 10));
    }

    private static PdfTextLayer.Page twoGlyphs(PdfTextLayer.Box first, PdfTextLayer.Box second) {
        return new PdfTextLayer.Page("AB", List.of(
                new PdfTextLayer.Range(0, 1, first), new PdfTextLayer.Range(1, 2, second)));
    }
}

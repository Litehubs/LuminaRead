package com.luminaread.ui;

import com.luminaread.model.Chapter;
import com.luminaread.model.ReaderSettings;
import org.junit.jupiter.api.Test;

import javax.swing.text.PlainDocument;
import java.util.List;

import static com.luminaread.ui.ReaderTextSearch.Direction.BACKWARD;
import static com.luminaread.ui.ReaderTextSearch.Direction.FORWARD;
import static org.junit.jupiter.api.Assertions.*;

class ReaderTextSearchTest {
    private static final ReaderTextSearch.Layout PAGED =
            new ReaderTextSearch.Layout(ReaderSettings.ReadingMode.PAGED, 600, false);
    private static final ReaderTextSearch.Layout SCROLL =
            new ReaderTextSearch.Layout(ReaderSettings.ReadingMode.SCROLL, 0, false);
    private static final ReaderTextSearch.Page FIRST = new ReaderTextSearch.Page(0, 0);

    @Test void searchesRenderedTextAcrossInlineMarkupAndEscapes() throws Exception {
        var chapters = List.of(chapter("<p><a title='секрет'>КНИ<b>ГА</b></a>&nbsp;&amp; <i>текст</i></p><!-- секрет -->"));
        var phrase = ReaderTextSearch.query(" книга   & текст ");
        assertMatch(FIRST, 0, false,
                ReaderTextSearch.find(chapters, SCROLL, phrase, FIRST, -1, FORWARD));
        assertNull(ReaderTextSearch.find(chapters, SCROLL, ReaderTextSearch.query("секрет"), FIRST, -1, FORWARD));
        assertNull(ReaderTextSearch.find(chapters, SCROLL, ReaderTextSearch.query("amp"), FIRST, -1, FORWARD));
        assertNull(ReaderTextSearch.find(chapters, SCROLL, ReaderTextSearch.query(".*"), FIRST, -1, FORWARD));
    }

    @Test void traversesCurrentAndAdjacentPagesInBothDirectionsAndWraps() throws Exception {
        String filler = "а".repeat(390);
        var chapters = List.of(chapter("<p>слово слово " + filler + "</p><p>слово " + filler + "</p>"),
                chapter("<p>ещё слово</p>"));
        var query = ReaderTextSearch.query("слово");
        var secondPage = new ReaderTextSearch.Page(0, 1);
        var nextChapter = new ReaderTextSearch.Page(1, 0);
        assertMatch(FIRST, 0, false,
                ReaderTextSearch.find(chapters, PAGED, query, FIRST, -1, FORWARD));
        assertMatch(FIRST, 1, false,
                ReaderTextSearch.find(chapters, PAGED, query, FIRST, 0, FORWARD));
        assertMatch(secondPage, 0, false,
                ReaderTextSearch.find(chapters, PAGED, query, FIRST, 1, FORWARD));
        assertMatch(nextChapter, 0, false,
                ReaderTextSearch.find(chapters, PAGED, query, secondPage, 0, FORWARD));
        assertMatch(FIRST, 0, true,
                ReaderTextSearch.find(chapters, PAGED, query, nextChapter, 0, FORWARD));
        assertMatch(nextChapter, 0, true,
                ReaderTextSearch.find(chapters, PAGED, query, FIRST, 0, BACKWARD));
        assertMatch(FIRST, 1, false,
                ReaderTextSearch.find(chapters, PAGED, query, secondPage, 0, BACKWARD));

        var spread = new ReaderTextSearch.Layout(ReaderSettings.ReadingMode.PAGED, 600, true);
        for (var layout : List.of(SCROLL, spread)) {
            assertMatch(FIRST, 2, false,
                    ReaderTextSearch.find(chapters, layout, query, FIRST, 1, FORWARD));
        }
    }

    @Test void findsAndHighlightsPhrasesAcrossPageBreaksInEitherDirection() throws Exception {
        var book = chapter("<p>" + "а".repeat(396) + " старую</p><p><b>КНИГУ</b> и начал читать.</p>");
        var phrase = ReaderTextSearch.query("старую книгу");
        var kit = new ReaderHtmlKit();
        assertEquals(2, PAGED.pages(book).size());
        var secondPage = new ReaderTextSearch.Page(0, 1);
        for (var match : List.of(
                ReaderTextSearch.find(List.of(book), PAGED, phrase, FIRST, -1, FORWARD),
                ReaderTextSearch.find(List.of(book), PAGED, phrase, secondPage, -1, BACKWARD))) {
            assertMatch(FIRST, 0, false, match);
            assertTrue(match.continues());
            assertEquals("старую", highlight(kit, PAGED.pages(book).get(0), match));
        }

        var spread = new ReaderTextSearch.Layout(ReaderSettings.ReadingMode.PAGED, 600, true);
        var largerPage = new ReaderTextSearch.Layout(ReaderSettings.ReadingMode.PAGED, 900, false);
        for (var layout : List.of(SCROLL, spread, largerPage)) {
            var result = ReaderTextSearch.find(List.of(book), layout, phrase, FIRST, -1, FORWARD);
            assertMatch(FIRST, 0, false, result);
            assertFalse(result.continues());
            assertTrue(highlight(kit, layout.pages(book).get(0), result).matches("(?U)старую\\s+КНИГУ"));
        }
    }

    @Test void mapsCollapsedWhitespaceBackToExactDocumentOffsets() throws Exception {
        String text = "\n\nкнига\n\u00a0  & текст\nКнига & ТЕКСТ";
        var document = new PlainDocument();
        document.insertString(0, text, null);
        var first = ReaderTextSearch.locate(document, new ReaderTextSearch.Range(0, 11));
        var second = ReaderTextSearch.locate(document, new ReaderTextSearch.Range(11, 22));
        assertEquals("книга\n\u00a0  & текст", text.substring(first.start(), first.end()));
        assertEquals("Книга & ТЕКСТ", text.substring(second.start(), second.end()));
        assertNull(ReaderTextSearch.locate(document, new ReaderTextSearch.Range(22, 33)));
    }

    @Test void nelWhitespaceUsesTheSameOffsetsInBothSearchAndPageIndex() throws Exception {
        var book = chapter("<p>" + "а".repeat(395) + "\u0085старая</p><p>книга</p>");
        var phrase = ReaderTextSearch.query("старая\u0085книга");
        var kit = new ReaderHtmlKit();
        assertEquals(2, PAGED.pages(book).size());
        var match = ReaderTextSearch.find(List.of(book), PAGED, phrase, FIRST, -1, FORWARD);
        assertMatch(FIRST, 0, false, match);
        assertTrue(match.continues());
        assertEquals("старая", highlight(kit, PAGED.pages(book).get(0), match));

        var separate = ReaderTextSearch.find(List.of(chapter("<p>старая\u0085книга\u0085в библиотеке</p>")),
                SCROLL, ReaderTextSearch.query("в библиотеке"), FIRST, -1, FORWARD);
        assertMatch(FIRST, 0, false, separate);
        assertEquals(new ReaderTextSearch.Range(11, 22), separate.visible());
    }

    @Test void paginationNeverReturnsAnotherChaptersContentOnHashCollision() throws Exception {
        var first = chapter("<p>Aa</p>");
        var second = chapter("<p>BB</p>");
        assertEquals(first.getHtmlContent().hashCode(), second.getHtmlContent().hashCode());
        assertTrue(PAGED.pages(first).get(0).contains("Aa"));
        assertMatch(FIRST, 0, false,
                ReaderTextSearch.find(List.of(second), PAGED, ReaderTextSearch.query("BB"), FIRST, -1, FORWARD));
    }

    private static Chapter chapter(String html) {
        return new Chapter(0, "Глава", html, "");
    }

    private static void assertMatch(ReaderTextSearch.Page page, int occurrence, boolean wrapped,
                                    ReaderTextSearch.Match actual) {
        assertNotNull(actual);
        assertEquals(page, actual.page());
        assertEquals(occurrence, actual.occurrence());
        assertEquals(wrapped, actual.wrapped());
    }

    private static String highlight(ReaderHtmlKit kit, String html, ReaderTextSearch.Match match) throws Exception {
        var doc = ReaderTextSearch.readPage(kit, html);
        var range = ReaderTextSearch.locate(doc, match.visible());
        assertNotNull(range);
        return doc.getText(range.start(), range.end() - range.start());
    }
}

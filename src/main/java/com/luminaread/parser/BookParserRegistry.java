package com.luminaread.parser;

import com.luminaread.model.BookContent;

import java.io.File;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Selects a registered parser for the detected book format. */
public class BookParserRegistry {
    private static final String UNKNOWN = "UNKNOWN";

    private static final BookParserRegistry INSTANCE = new BookParserRegistry();

    private final List<BookParser> parsers = new CopyOnWriteArrayList<>();
    private final TxtMarkdownParser textParser = new TxtMarkdownParser();
    private volatile BookParser fallbackParser = textParser;

    public BookParserRegistry() {
        initDefaultParsers();
    }

    /**
     * Returns the global default singleton registry instance.
     */
    public static BookParserRegistry getInstance() {
        return INSTANCE;
    }

    private void initDefaultParsers() {
        parsers.add(new Fb2Parser());
        parsers.add(new EpubParser());
        parsers.add(new PdfParser());
        parsers.add(new CbzParser());
        parsers.add(textParser);
    }

    /**
     * Registers a new {@link BookParser}.
     * Specialized parsers are inserted ahead of the fallback plain-text parser so they take precedence.
     *
     * @param parser the parser instance to register
     */
    public synchronized void registerParser(BookParser parser) {
        Objects.requireNonNull(parser, "parser must not be null");
        int index = parsers.indexOf(textParser);
        parsers.add(index < 0 ? parsers.size() : index, parser);
    }

    /**
     * Registers a new {@link BookParser} at the specified priority index.
     *
     * @param index insertion index
     * @param parser the parser instance to register
     */
    public synchronized void registerParser(int index, BookParser parser) {
        Objects.requireNonNull(parser, "parser must not be null");
        parsers.add(index, parser);
    }

    /**
     * Unregisters a previously registered {@link BookParser}.
     *
     * @param parser the parser instance to remove
     * @return true if removed, false if not found
     */
    public synchronized boolean unregisterParser(BookParser parser) {
        return parsers.remove(parser);
    }

    /**
     * Returns an unmodifiable view of all registered parsers in evaluation order.
     */
    public List<BookParser> getRegisteredParsers() {
        return Collections.unmodifiableList(parsers);
    }

    /**
     * Returns the fallback parser used when specialized parsing produces empty chapters.
     */
    public BookParser getFallbackParser() {
        return fallbackParser;
    }

    /**
     * Configures the fallback parser.
     */
    public void setFallbackParser(BookParser fallbackParser) {
        this.fallbackParser = fallbackParser;
    }

    /**
     * Finds the first registered parser that supports the specified file and/or format hint.
     *
     * @param file the book file to check (may be null)
     * @param formatHint detected format hint (may be null)
     * @return matching BookParser if found
     */
    public Optional<BookParser> findParser(File file, String formatHint) {
        // A detected signature is more reliable than a filename supplied by a server.
        if (formatHint != null) {
            for (BookParser parser : parsers) {
                if (parser.supports(null, formatHint)) return Optional.of(parser);
            }
        }
        for (BookParser parser : parsers) {
            if (parser.supports(file, formatHint)) {
                return Optional.of(parser);
            }
        }
        if (formatHint != null) {
            for (BookParser parser : parsers) {
                if (formatHint.equalsIgnoreCase(parser.getSupportedFormat())) {
                    return Optional.of(parser);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Inspects magic headers, zip entries, and file extensions to determine the format label.
     *
     * @param file the file to inspect
     * @return recognized format label or "UNKNOWN"
     */
    public String detectFormatLabel(File file) {
        return detectFormatLabel(file, null);
    }

    private String detectFormatLabel(File file, String savedFormat) {
        if (file != null) {
            String format = BookFormat.detect(file, savedFormat);
            if (format != null) return format;
            for (BookParser parser : parsers) {
                if (parser != textParser && parser.supports(file, null)) return parser.getSupportedFormat();
            }
        }
        return UNKNOWN;
    }

    public boolean supports(File file) {
        if (file == null || !file.isFile()) return false;
        String format = detectFormatLabel(file);
        return !UNKNOWN.equals(format) && findParser(file, format).isPresent();
    }

    /**
     * Parses the book file by detecting its format, selecting the matching registered parser,
     * and applying the fallback parser if needed.
     *
     * @param file the book file to parse
     * @return structured BookContent
     * @throws Exception if parsing fails
     */
    public BookContent parseBook(File file) throws Exception {
        return read(file).content();
    }

    public record Parsed(String format, BookContent content) {}

    public Parsed read(File file) throws Exception {
        return read(file, null);
    }

    /** Preserves the saved text format when the content has no more specific signature. */
    public Parsed read(File file, String savedFormat) throws Exception {
        String format = detectFormatLabel(file, savedFormat);
        BookParser fallback = fallbackParser;
        BookParser alternative = fallback != textParser || textParser.supports(null, format) ? fallback : null;
        BookParser parser = UNKNOWN.equals(format) ? alternative : findParser(file, format).orElse(alternative);
        if (parser == null) throw new IOException("Формат файла не поддерживается: " + file);

        BookContent content = parse(parser, file, format);
        if (content.getChapters().isEmpty() && alternative != null && parser != alternative) {
            BookContent fallbackContent = parse(alternative, file, format);
            if (!fallbackContent.getChapters().isEmpty()) content = fallbackContent;
        }
        return new Parsed(format, content);
    }

    private BookContent parse(BookParser parser, File file, String format) throws Exception {
        if (parser == textParser) return textParser.parse(file, format);
        return parser.parse(file);
    }
}

package com.luminaread.parser;

/** Checks decoded book text so UTF-16 and the supported legacy encodings use the same rules. */
final class BookText {
    private BookText() {}

    static boolean hasTextCharacters(String text) {
        for (int i = 0; i < text.length(); i++) {
            char character = text.charAt(i);
            if (Character.isISOControl(character) && character != '\t' && character != '\n'
                    && character != '\r' && character != '\f') return false;
        }
        return true;
    }
}

package com.luminaread.service;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

public final class BookFileMissingException extends IOException {
    private static final long serialVersionUID = 1L;

    BookFileMissingException(Path path, NoSuchFileException cause) {
        super("Файл книги не найден по пути: " + path, cause);
    }
}

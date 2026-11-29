package com.luminaread.model;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public record BookCollection(String id, String name, List<String> bookIds) implements Serializable {
    private static final long serialVersionUID = 1L;

    public BookCollection {
        Objects.requireNonNull(id);
        name = Objects.requireNonNull(name).strip();
        if (name.isEmpty() || name.length() > 80 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Название коллекции должно содержать от 1 до 80 символов.");
        }
        bookIds = new ArrayList<>(bookIds);
    }

    @Override public List<String> bookIds() {
        return java.util.Collections.unmodifiableList(bookIds);
    }
}

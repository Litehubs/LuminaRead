package com.luminaread.service.manga;

import java.io.IOException;

@FunctionalInterface
interface ChapterResponse {
    String get(String url) throws IOException;
}

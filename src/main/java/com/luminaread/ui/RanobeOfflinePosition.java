package com.luminaread.ui;

import java.util.Map;

/** A bounded history of positions within the last offline chapter of each title. */
record RanobeOfflinePosition(int mode, int page, int scroll) {
    private static final String PREFIX = "offline-position:";
    private static final int MAX_TITLES = 64;
    private static final int MAX_ID = 4096;
    static final int SCROLL_SCALE = 1000;

    static RanobeOfflinePosition read(Map<String, String> preferences, String title, String chapter, int mode) {
        String saved = preferences.get(PREFIX + title);
        if (saved != null && saved.length() <= MAX_ID + 32) {
            String[] fields = saved.split(",", 4);
            if (fields.length == 4 && chapter.equals(fields[3]) && Integer.toString(mode).equals(fields[0])) {
                try {
                    int page = Integer.parseInt(fields[1]);
                    int scroll = Integer.parseInt(fields[2]);
                    if (page >= 0 && scroll >= 0 && scroll <= SCROLL_SCALE) {
                        return new RanobeOfflinePosition(mode, page, scroll);
                    }
                } catch (NumberFormatException ignored) {
                    // The saved chapter still opens from the beginning.
                }
            }
        }
        return new RanobeOfflinePosition(mode, 0, 0);
    }

    boolean remember(Map<String, String> preferences, String title, String chapter) {
        if (title.length() > MAX_ID || chapter.length() > MAX_ID) return false;
        String key = PREFIX + title;
        String value = mode + "," + page + "," + scroll + "," + chapter;
        if (value.equals(preferences.get(key))) return false;
        preferences.remove(key);
        preferences.put(key, value);
        var saved = preferences.keySet().stream().filter(name -> name.startsWith(PREFIX)).toList();
        saved.stream().limit(Math.max(0, saved.size() - MAX_TITLES)).forEach(preferences::remove);
        return true;
    }
}

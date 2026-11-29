package com.luminaread.service.catalog;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.ranobe.RanobeChapter;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Compares available chapters with a saved reading position. */
public final class ChapterUpdates {
    private static final Logger LOG = Logger.getLogger(ChapterUpdates.class.getName());
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,12}(?:[.,][0-9]{1,12})?");

    private ChapterUpdates() {}

    public enum Status { NEW, CAUGHT_UP, NOT_STARTED, NO_CHAPTERS, UNKNOWN_POSITION, UNAVAILABLE }

    public record Progress(String id, String number) {}

    public record Result(Status status, int newChapters, String latest) {}

    public record Title(String name, Callable<Result> check) {}

    public record Entry(String name, Result result) {}

    public static List<Entry> check(List<Title> titles) {
        List<Entry> results = new ArrayList<>(titles.size());
        for (Title title : titles) {
            checkInterrupted();
            Result result;
            try {
                result = title.check().call();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            } catch (CancellationException ex) {
                throw ex;
            } catch (Exception ex) {
                checkInterrupted();
                LOG.log(Level.WARNING, "Не удалось проверить главы избранного тайтла", ex);
                result = new Result(Status.UNAVAILABLE, 0, "");
            }
            checkInterrupted();
            results.add(new Entry(title.name(), result));
        }
        return List.copyOf(results);
    }

    public static Result manga(List<MangaChapter> chapters, String language, Progress progress) {
        List<Chapter> available = new ArrayList<>();
        Position saved = progress == null ? null : position(null, progress.number());
        for (MangaChapter chapter : chapters) {
            if (progress != null && !progress.id().isBlank() && progress.id().equals(chapter.id)) {
                saved = position(null, chapter.number);
            }
            if (language.equalsIgnoreCase(chapter.language)) {
                available.add(new Chapter(chapter.id, null, chapter.number));
            }
        }
        return compare(available, progress, saved);
    }

    public static Result ranobe(List<? extends RanobeChapter> chapters, Progress progress) {
        List<Chapter> available = new ArrayList<>();
        for (RanobeChapter chapter : chapters) {
            available.add(new Chapter(chapter.id, chapter.volume, chapter.number));
        }
        return compare(available, progress, savedRanobePosition(available, progress));
    }

    private static Position savedRanobePosition(List<Chapter> chapters, Progress progress) {
        if (progress == null) return null;
        if (!progress.id().isBlank()) {
            for (Chapter chapter : chapters) {
                if (progress.id().equals(chapter.id())) return position(chapter.volume(), chapter.number());
            }
            return null;
        }
        BigDecimal savedNumber = number(progress.number());
        if (savedNumber == null) return null;
        Position match = null;
        for (Chapter chapter : chapters) {
            BigDecimal chapterNumber = number(chapter.number());
            if (chapterNumber == null || savedNumber.compareTo(chapterNumber) != 0) continue;
            Position candidate = position(chapter.volume(), chapter.number());
            if (candidate == null || (match != null && match.compareTo(candidate) != 0)) return null;
            match = candidate;
        }
        return match;
    }

    private static Result compare(List<Chapter> chapters, Progress progress, Position saved) {
        if (chapters.isEmpty()) return new Result(Status.NO_CHAPTERS, 0, "");
        TreeSet<Position> positions = new TreeSet<>();
        boolean incompleteOrder = false;
        for (Chapter chapter : chapters) {
            Position position = position(chapter.volume(), chapter.number());
            if (position == null) incompleteOrder = true;
            else positions.add(position);
        }
        String latest = positions.isEmpty() ? "" : positions.last().label();
        if (progress == null) return new Result(Status.NOT_STARTED, 0, latest);
        if (saved == null) return new Result(Status.UNKNOWN_POSITION, 0, latest);
        int count = positions.tailSet(saved, false).size();
        if (count > 0) return new Result(Status.NEW, count, latest);
        return new Result(incompleteOrder ? Status.UNKNOWN_POSITION : Status.CAUGHT_UP, 0, latest);
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static Position position(String volume, String chapter) {
        BigDecimal parsedChapter = number(chapter);
        BigDecimal parsedVolume = number(volume);
        if (parsedChapter == null || (volume != null && parsedVolume == null)) return null;
        return new Position(parsedVolume, parsedChapter);
    }

    private static BigDecimal number(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (!NUMBER.matcher(trimmed).matches()) return null;
        return new BigDecimal(trimmed.replace(',', '.'));
    }

    private record Chapter(String id, String volume, String number) {}

    private record Position(BigDecimal volume, BigDecimal chapter) implements Comparable<Position> {
        @Override public int compareTo(Position other) {
            if (volume != null) {
                int order = volume.compareTo(other.volume);
                if (order != 0) return order;
            }
            return chapter.compareTo(other.chapter);
        }

        String label() {
            String label = "гл. " + chapter.stripTrailingZeros().toPlainString();
            return volume == null ? label : "т. " + volume.stripTrailingZeros().toPlainString() + ", " + label;
        }
    }
}

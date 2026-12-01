package com.luminaread.service.catalog;

import com.luminaread.model.manga.MangaChapter;
import com.luminaread.model.ranobe.RanobeChapter;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/** Compares available chapters with a saved reading position. */
public final class ChapterUpdates {
    private static final Logger LOG = Logger.getLogger(ChapterUpdates.class.getName());
    private static final Pattern NUMBER = Pattern.compile("[0-9]{1,12}(?:[.,][0-9]{1,12})?");
    private static final int PARALLEL_SOURCES = 3;
    private static final Duration CHECK_BUDGET = Duration.ofSeconds(25);

    private ChapterUpdates() {}

    public enum Status { NEW, CAUGHT_UP, NOT_STARTED, NO_CHAPTERS, UNKNOWN_POSITION, UNAVAILABLE, TIMED_OUT }

    public record Progress(String id, String volume, String number) {
        public Progress {
            id = id == null ? "" : id;
            volume = volume == null ? "" : volume;
            number = number == null ? "" : number;
        }

        public Progress(String id, String number) {
            this(id, "", number);
        }
    }

    public record Result(Status status, int newChapters, String latest) {}

    public record Title(String name, String source, Callable<Result> check) {
        public Title(String name, Callable<Result> check) {
            this(name, "", check);
        }
    }

    public record Entry(String name, Result result) {}

    public static List<Entry> check(List<Title> titles) {
        return check(titles, entry -> {});
    }

    public static List<Entry> check(List<Title> titles, Consumer<Entry> completed) {
        return check(titles, completed, CHECK_BUDGET);
    }

    static List<Entry> check(List<Title> titles, Consumer<Entry> completed, Duration budget) {
        if (titles.isEmpty()) return List.of();
        long deadline = System.nanoTime() + budget.toNanos();
        var executor = Executors.newFixedThreadPool(PARALLEL_SOURCES, task -> {
            var thread = new Thread(task, "favorite-chapters");
            thread.setDaemon(true);
            return thread;
        });
        var queue = new ExecutorCompletionService<Checked>(executor);
        var bySource = new LinkedHashMap<String, ArrayDeque<Integer>>();
        for (int i = 0; i < titles.size(); i++) {
            bySource.computeIfAbsent(titles.get(i).source(), source -> new ArrayDeque<>()).add(i);
        }
        Set<Future<Checked>> running = new HashSet<>();
        Set<String> busy = new HashSet<>();
        Entry[] ordered = new Entry[titles.size()];
        try {
            for (int checked = 0; checked < titles.size(); checked++) {
                long remaining = deadline - System.nanoTime();
                if (remaining > 0) startChecks(titles, bySource, busy, running, queue);
                Future<Checked> ready = remaining > 0 ? queue.poll(remaining, TimeUnit.NANOSECONDS) : queue.poll();
                if (ready == null) break;
                running.remove(ready);
                Checked result = ready.get();
                Title title = titles.get(result.index());
                busy.remove(title.source());
                Entry entry = new Entry(title.name(), result.result());
                ordered[result.index()] = entry;
                completed.accept(entry);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException();
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
                throw new CancellationException();
            }
            if (ex.getCause() instanceof CancellationException cancelled) throw cancelled;
            if (ex.getCause() instanceof Error error) throw error;
            throw new IllegalStateException(ex.getCause());
        } finally {
            running.forEach(task -> task.cancel(true));
            executor.shutdownNow();
        }
        for (int i = 0; i < ordered.length; i++) {
            if (ordered[i] == null) ordered[i] = new Entry(titles.get(i).name(), new Result(Status.TIMED_OUT, 0, ""));
        }
        return List.of(ordered);
    }

    private static void startChecks(List<Title> titles, Map<String, ArrayDeque<Integer>> bySource, Set<String> busy,
                                    Set<Future<Checked>> running, ExecutorCompletionService<Checked> queue) {
        for (var group : bySource.entrySet()) {
            if (running.size() == PARALLEL_SOURCES) return;
            if (group.getValue().isEmpty() || !busy.add(group.getKey())) continue;
            int index = group.getValue().remove();
            running.add(queue.submit(() -> new Checked(index, checkTitle(titles.get(index)))));
        }
    }

    private static Result checkTitle(Title title) throws InterruptedException {
        checkInterrupted();
        try {
            return title.check().call();
        } catch (InterruptedException | CancellationException ex) {
            throw ex;
        } catch (Exception ex) {
            checkInterrupted();
            LOG.log(Level.WARNING, "Не удалось проверить главы избранного тайтла", ex);
            return new Result(Status.UNAVAILABLE, 0, "");
        }
    }

    private record Checked(int index, Result result) {}

    public static Result manga(List<MangaChapter> chapters, String language, Progress progress) {
        List<Chapter> available = new ArrayList<>();
        Chapter exact = null;
        for (MangaChapter chapter : chapters) {
            Chapter release = new Chapter(chapter.id, chapter.volume, chapter.number);
            if (progress != null && !progress.id().isBlank() && progress.id().equals(chapter.id)) {
                exact = release;
            }
            if (language.equalsIgnoreCase(chapter.language)) {
                available.add(release);
            }
        }
        Position saved = savedMangaPosition(exact, progress);
        boolean usesVolumes = available.stream().anyMatch(chapter -> !chapter.volume().isBlank())
                || saved != null && saved.volume() != null;
        if (usesVolumes && exact == null && saved != null && saved.volume() == null) {
            saved = uniquePosition(available, progress.number());
        }
        return compare(available, progress, saved, usesVolumes);
    }

    private static Position savedMangaPosition(Chapter exact, Progress progress) {
        if (progress == null) return null;
        String volume = exact != null && !exact.volume().isBlank() ? exact.volume() : progress.volume();
        Position saved = position(volume, exact != null ? exact.number() : progress.number());
        if (saved == null || saved.volume() != null) return saved;
        if (!progress.id().isBlank()) {
            // Older MangaLib profiles retained the volume in their exact release ID.
            String[] parts = progress.id().split("\\|", -1);
            if (parts.length == 4) {
                Position legacy = position(parts[1], parts[2]);
                if (legacy != null && legacy.volume() != null && saved.chapter().compareTo(legacy.chapter()) == 0) {
                    return legacy;
                }
            }
        }
        return saved;
    }

    public static Result ranobe(List<? extends RanobeChapter> chapters, Progress progress) {
        List<Chapter> available = new ArrayList<>();
        for (RanobeChapter chapter : chapters) {
            available.add(new Chapter(chapter.id, chapter.volume, chapter.number));
        }
        return compare(available, progress, savedRanobePosition(available, progress), false);
    }

    private static Position savedRanobePosition(List<Chapter> chapters, Progress progress) {
        if (progress == null) return null;
        if (!progress.id().isBlank()) {
            for (Chapter chapter : chapters) {
                if (progress.id().equals(chapter.id())) return position(chapter.volume(), chapter.number());
            }
            return null;
        }
        return uniquePosition(chapters, progress.number());
    }

    private static Position uniquePosition(List<Chapter> chapters, String savedLabel) {
        BigDecimal savedNumber = number(savedLabel);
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

    private static Result compare(List<Chapter> chapters, Progress progress, Position saved, boolean usesVolumes) {
        if (chapters.isEmpty()) return new Result(Status.NO_CHAPTERS, 0, "");
        TreeSet<Position> positions = new TreeSet<>();
        boolean incompleteOrder = false;
        for (Chapter chapter : chapters) {
            Position position = position(chapter.volume(), chapter.number());
            if (position == null || usesVolumes && position.volume() == null) incompleteOrder = true;
            else positions.add(position);
        }
        String latest = positions.isEmpty() ? "" : positions.last().label();
        if (progress == null) return new Result(Status.NOT_STARTED, 0, latest);
        if (saved == null || usesVolumes && saved.volume() == null) {
            return new Result(Status.UNKNOWN_POSITION, 0, latest);
        }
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
        if (parsedChapter == null || (volume != null && !volume.isBlank() && parsedVolume == null)) return null;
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
            if (volume != null && other.volume != null) {
                int order = volume.compareTo(other.volume);
                if (order != 0) return order;
            } else if (volume != other.volume) {
                return volume == null ? -1 : 1;
            }
            return chapter.compareTo(other.chapter);
        }

        String label() {
            String label = "гл. " + chapter.stripTrailingZeros().toPlainString();
            return volume == null ? label : "т. " + volume.stripTrailingZeros().toPlainString() + ", " + label;
        }
    }
}

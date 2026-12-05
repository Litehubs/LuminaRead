package com.luminaread.ui;

import javax.swing.SwingUtilities;
import java.awt.image.BufferedImage;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Loads a page off the event thread and discards results from an obsolete reader state. */
final class MangaPageLoader {
    private static final Logger LOG = Logger.getLogger(MangaPageLoader.class.getName());
    private final Executor executor;
    private final Function<String, BufferedImage> loadImage;
    private final IntPredicate isCurrent;

    MangaPageLoader(Executor executor, Function<String, BufferedImage> loadImage, IntPredicate isCurrent) {
        this.executor = Objects.requireNonNull(executor);
        this.loadImage = Objects.requireNonNull(loadImage);
        this.isCurrent = Objects.requireNonNull(isCurrent);
    }

    Runnable load(String url, int token, Consumer<BufferedImage> completion) {
        return load(() -> loadImage.apply(url), token, completion);
    }

    Runnable load(Callable<BufferedImage> source, int token, Consumer<BufferedImage> completion) {
        Objects.requireNonNull(completion);
        var cancelled = new AtomicBoolean();
        var task = new FutureTask<Void>(() -> {
            if (cancelled.get() || !isCurrent.test(token)) return;
            BufferedImage result;
            try {
                result = source.call();
            } catch (Exception ex) {
                if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                if (cancelled.get() || !isCurrent.test(token)) return;
                LOG.log(Level.WARNING, "Не удалось загрузить страницу манги", ex);
                result = null;
            }
            deliver(result, token, cancelled, completion);
        }, null);
        try {
            if (isCurrent.test(token)) executor.execute(task);
        } catch (RejectedExecutionException ex) {
            if (isCurrent.test(token)) {
                LOG.log(Level.WARNING, "Не удалось запустить загрузку страницы манги", ex);
                deliver(null, token, cancelled, completion);
            }
        }
        return () -> {
            cancelled.set(true);
            task.cancel(true);
        };
    }

    private void deliver(BufferedImage image, int token, AtomicBoolean cancelled, Consumer<BufferedImage> completion) {
        if (cancelled.get() || !isCurrent.test(token)) return;
        SwingUtilities.invokeLater(() -> {
            if (!cancelled.get() && isCurrent.test(token)) completion.accept(image);
        });
    }
}

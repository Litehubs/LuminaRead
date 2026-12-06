package com.luminaread.ui;

import com.luminaread.service.update.AppUpdates.Release;
import org.junit.jupiter.api.Test;

import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.io.IOException;
import java.net.URI;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.luminaread.ui.MangaDetailsRaceTest.Probe.await;
import static com.luminaread.ui.MangaDetailsRaceTest.Probe.findButton;
import static org.junit.jupiter.api.Assertions.*;

class AppUpdatesSectionTest {
    private static final String CHECK = "Проверить обновления";
    private static final URI JAR = URI.create("https://github.com/Litehubs/LuminaRead/releases/download/v2.2.0/LuminaRead.jar");
    private static final URI PAGE = URI.create("https://github.com/Litehubs/LuminaRead/releases/tag/v2.2.0");

    @Test void checkIsManualAndDownloadOpensOnlyAfterAnExplicitClick() throws Exception {
        var fetches = new AtomicInteger();
        var opened = new AtomicReference<URI>();
        String text = "<html>Текст выпуска</html>\n• Добавлен поиск";
        var panel = onEdt(() -> new AppUpdatesSection(Optional.of("2.1.0"), () -> {
            assertFalse(SwingUtilities.isEventDispatchThread());
            fetches.incrementAndGet();
            return new Release("2.2.0", text, "LuminaRead.jar", JAR);
        }, address -> {
            assertFalse(SwingUtilities.isEventDispatchThread());
            opened.set(address);
        }));
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(0, fetches.get());
            findButton(panel, CHECK).doClick(0);
            findButton(panel, CHECK).doClick(0);
        });
        await(() -> hasMessage(panel, "Доступна новая версия — 2.2.0."), "new release missing");
        SwingUtilities.invokeAndWait(() -> {
            assertEquals(1, fetches.get());
            assertNull(opened.get());
            var scroll = Arrays.stream(panel.getComponents()).filter(JScrollPane.class::isInstance)
                    .map(JScrollPane.class::cast).findFirst().orElseThrow();
            var notes = (JTextArea) scroll.getViewport().getView();
            assertTrue(scroll.isVisible());
            assertFalse(notes.isEditable());
            assertEquals(text, notes.getText());
            for (var theme : ThemePalette.PRESETS.values()) {
                panel.applyTheme(theme);
                assertEquals(theme.getTextPrimary(), notes.getForeground());
                assertEquals(theme.getCardBackground(), notes.getBackground());
            }
            findButton(panel, "Скачать LuminaRead.jar").doClick(0);
        });
        await(() -> hasMessage(panel, "Ссылка открыта в браузере."), "browser did not open");
        assertEquals(JAR, opened.get());
    }

    @Test void retryClearsStaleDownloadAndHandlesAlreadyInstalledRelease() throws Exception {
        var calls = new AtomicInteger();
        var panel = onEdt(() -> new AppUpdatesSection(Optional.of("2.1.0"), () -> switch (calls.incrementAndGet()) {
            case 1 -> new Release("2.2.0", "Изменения", "LuminaRead.jar", JAR);
            case 2 -> throw new IOException("offline");
            default -> new Release("2.1.0", "", "", PAGE);
        }, address -> fail("unexpected browser launch")));
        SwingUtilities.invokeAndWait(() -> findButton(panel, CHECK).doClick(0));
        await(() -> hasMessage(panel, "Доступна новая версия — 2.2.0."), "initial release missing");
        SwingUtilities.invokeAndWait(() -> {
            findButton(panel, CHECK).doClick(0);
            assertFalse(findButton(panel, "Скачать LuminaRead.jar").isVisible());
            findButton(panel, "Скачать LuminaRead.jar").doClick(0);
        });
        await(() -> hasMessage(panel, "Не удалось проверить обновления. Попробуйте ещё раз."), "offline status missing");
        SwingUtilities.invokeAndWait(() -> findButton(panel, CHECK).doClick(0));
        await(() -> hasMessage(panel, "Обновлений нет. Последний выпуск — 2.1.0."), "current release missing");
        SwingUtilities.invokeAndWait(() -> assertFalse(findButton(panel, "Скачать LuminaRead.jar").isVisible()));
    }

    @Test void unknownInstalledVersionOffersReleasePageAndRecoversFromBrowserFailure() throws Exception {
        var opens = new AtomicInteger();
        var panel = onEdt(() -> new AppUpdatesSection(Optional.empty(),
                () -> new Release("2.2.0", "", "", PAGE), address -> {
            assertEquals(PAGE, address);
            if (opens.incrementAndGet() == 1) throw new IOException("unavailable");
        }));
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(hasMessage(panel, "Установленная версия неизвестна."));
            findButton(panel, CHECK).doClick(0);
        });
        await(() -> hasMessage(panel, "Последний выпуск — 2.2.0."), "latest version missing");
        SwingUtilities.invokeAndWait(() -> findButton(panel, "Открыть страницу выпуска").doClick(0));
        await(() -> hasMessage(panel, "Не удалось открыть браузер. Попробуйте ещё раз."), "browser error missing");
        SwingUtilities.invokeAndWait(() -> findButton(panel, "Открыть страницу выпуска").doClick(0));
        await(() -> hasMessage(panel, "Ссылка открыта в браузере."), "browser retry failed");
        assertEquals(2, opens.get());
    }

    @Test void disposingInterruptsPendingCheckAndKeepsActionsDisabled() throws Exception {
        var started = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        var stopped = new CountDownLatch(1);
        var panel = onEdt(() -> new AppUpdatesSection(Optional.empty(), () -> {
            started.countDown();
            try {
                unblock.await();
            } finally {
                stopped.countDown();
            }
            return new Release("2.2.0", "", "", PAGE);
        }, address -> fail("unexpected browser launch")));
        try {
            SwingUtilities.invokeAndWait(() -> findButton(panel, CHECK).doClick(0));
            assertTrue(started.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(panel::disposeResources);
            assertTrue(stopped.await(5, TimeUnit.SECONDS));
            SwingUtilities.invokeAndWait(() -> {
                assertFalse(findButton(panel, CHECK).isEnabled());
                assertTrue(hasMessage(panel, "Проверяю обновления…"));
            });
        } finally {
            unblock.countDown();
        }
    }

    private static boolean hasMessage(AppUpdatesSection panel, String message) {
        return Arrays.stream(panel.getComponents()).anyMatch(c -> c instanceof JLabel label && label.getText().equals(message));
    }

    private static <T> T onEdt(Callable<T> action) throws Exception {
        var task = new FutureTask<>(action);
        SwingUtilities.invokeAndWait(task);
        return task.get();
    }
}

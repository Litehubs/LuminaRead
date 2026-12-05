package com.luminaread.ui;

import com.luminaread.util.WrapLayout;

import javax.swing.*;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.function.IntConsumer;

final class TitleChapterBrowser extends JPanel {
    private final JList<?> chapters;
    private final JLabel status;
    private final JComponent filter;
    private final JButton read = new JButton("▶ Читать выбранную главу");
    private final JButton download;
    private final JButton onDevice = new JButton("На устройстве");
    private final JLabel downloadStatus;
    private final JScrollPane scroll;

    TitleChapterBrowser(JList<?> chapters, JLabel status, JComponent filter, IntConsumer openChapter,
                        JButton download, JLabel downloadStatus, Runnable openDownloads) {
        super(new BorderLayout(0, 8));
        this.chapters = chapters;
        this.status = status;
        this.filter = filter;
        this.download = download;
        this.downloadStatus = downloadStatus;
        setOpaque(false);

        chapters.setCellRenderer(new ThemedListCellRenderer());
        chapters.setFont(ModernUiFactory.uiFont(Font.PLAIN, 14));
        chapters.setFixedCellHeight(38);
        chapters.getAccessibleContext().setAccessibleName("Главы");
        chapters.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent event) {
                if (event.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(event)) {
                    int index = chapters.locationToIndex(event.getPoint());
                    Rectangle bounds = index < 0 ? null : chapters.getCellBounds(index, index);
                    if (bounds != null && bounds.contains(event.getPoint())) {
                        openChapter.accept(index);
                    }
                }
            }
        });

        JPanel header = new JPanel(new BorderLayout(0, 6));
        header.setOpaque(false);
        if (filter != null) {
            header.add(filter, BorderLayout.NORTH);
        }
        header.add(status, BorderLayout.CENTER);
        JPanel actions = new JPanel(new WrapLayout(FlowLayout.LEADING, 8, 0));
        actions.setOpaque(false);
        actions.add(read);
        actions.add(download);
        actions.add(onDevice);
        JPanel actionArea = new JPanel(new BorderLayout(0, 4));
        actionArea.setOpaque(false);
        actionArea.add(actions, BorderLayout.CENTER);
        actionArea.add(downloadStatus, BorderLayout.SOUTH);
        header.add(actionArea, BorderLayout.SOUTH);
        onDevice.addActionListener(event -> openDownloads.run());

        read.addActionListener(event -> {
            if (chapters.getModel().getSize() > 0) {
                openChapter.accept(Math.max(0, chapters.getSelectedIndex()));
            }
        });
        chapters.getInputMap(WHEN_FOCUSED).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0), "readChapter");
        chapters.getActionMap().put("readChapter", new AbstractAction() {
            @Override public void actionPerformed(ActionEvent event) {
                read.doClick(0);
            }
        });

        scroll = new JScrollPane(chapters);
        FocusCue.follow(chapters, scroll);
        SmoothScrollUtil.enhance(scroll);
        add(header, BorderLayout.NORTH);
        add(scroll, BorderLayout.CENTER);
    }

    void applyTheme(ThemePalette theme) {
        chapters.setBackground(theme.getCardBackground());
        chapters.setForeground(theme.getTextPrimary());
        chapters.setSelectionBackground(theme.getAccent());
        chapters.setSelectionForeground(theme.getTextOnAccent());
        status.setForeground(theme.getTextSecondary());
        if (filter != null) {
            for (Component component : filter.getComponents()) {
                if (component instanceof JTextField field) ModernUiFactory.styleTextField(field, theme);
                else if (component instanceof JLabel label) label.setForeground(theme.getTextSecondary());
            }
        }
        ModernUiFactory.stylePrimaryButton(read, theme);
        ModernUiFactory.styleFlatButton(download, theme);
        ModernUiFactory.styleFlatButton(onDevice, theme);
        downloadStatus.setForeground(theme.getTextSecondary());
        ModernUiFactory.styleScrollPane(scroll, theme);
        scroll.getViewport().setBackground(theme.getCardBackground());
        scroll.setBorder(FocusCue.border(theme.getControlBorder(), theme.getTextPrimary(), chapters));
    }
}

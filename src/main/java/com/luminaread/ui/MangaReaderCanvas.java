package com.luminaread.ui;

import javax.swing.*;
import java.awt.*;

final class MangaReaderCanvas extends JPanel implements Scrollable {
    MangaReaderCanvas() {
        super(null);
    }

    @Override public Dimension getPreferredSize() {
        int width = getParent() instanceof JViewport viewport ? viewport.getExtentSize().width : getWidth();
        if (width <= 0) {
            for (Component child : getComponents()) width = Math.max(width, child.getPreferredSize().width);
        }
        int height = 0;
        for (Component child : getComponents()) height += heightOf(child, width);
        return new Dimension(width, height);
    }

    @Override public void doLayout() {
        int y = 0;
        for (Component child : getComponents()) {
            int height = heightOf(child, getWidth());
            child.setBounds(0, y, getWidth(), height);
            y += height;
        }
    }

    private static int heightOf(Component child, int width) {
        return child instanceof MangaPageView page ? page.heightForWidth(width) : child.getPreferredSize().height;
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return 64;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return 250;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {

        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}

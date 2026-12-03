package com.luminaread.ui;

import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;
import javax.swing.border.AbstractBorder;
import javax.swing.border.Border;
import java.awt.Color;
import java.awt.Component;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyEvent;

/** Controls the focus outline while leaving Swing's focus and key bindings in place. */
final class FocusCue {
    private static final Object OUTLINE_HOST = new Object();

    private FocusCue() {}

    static boolean visible(JComponent component) {
        return component.isFocusOwner() && !component.isPaintingForPrint() && usesKeyboard(component);
    }

    static boolean usesKeyboard(JComponent component) {
        JRootPane root = SwingUtilities.getRootPane(component);
        return root == null || root.getClientProperty(FocusCue.class) != Boolean.FALSE;
    }

    static Border border(Color edge, Color focus) {
        return border(edge, focus, null);
    }

    static Border border(Color edge, Color focus, JComponent owner) {
        return new AbstractBorder() {
            @Override public Insets getBorderInsets(Component c, Insets insets) {
                insets.set(2, 2, 2, 2);
                return insets;
            }

            @Override public void paintBorder(Component c, Graphics graphics, int x, int y, int width, int height) {
                boolean focused = c instanceof JComponent control && !control.isPaintingForPrint()
                        && visible(owner == null ? control : owner);
                if (!focused && edge == null) return;
                Graphics g = graphics.create();
                try {
                    if (focused) {
                        g.setColor(focus);
                        g.drawRoundRect(x + 1, y + 1, width - 3, height - 3, 8, 8);
                    } else {
                        g.setColor(edge);
                    }
                    g.drawRoundRect(x, y, width - 1, height - 1, 9, 9);
                } finally {
                    g.dispose();
                }
            }
        };
    }

    static void follow(JComponent owner, JComponent outlineHost) {
        owner.putClientProperty(OUTLINE_HOST, outlineHost);
        owner.addFocusListener(new FocusAdapter() {
            @Override public void focusGained(FocusEvent event) { outlineHost.repaint(); }
            @Override public void focusLost(FocusEvent event) { outlineHost.repaint(); }
        });
    }

    static void pointerPressed(Window owner, Component source) {
        if (source == null) return;
        input(owner, source instanceof Window window ? window : SwingUtilities.getWindowAncestor(source), false);
    }

    static void keyPressed(Window owner, KeyEvent event) {
        if (event.getID() != KeyEvent.KEY_PRESSED) return;
        switch (event.getKeyCode()) {
            case KeyEvent.VK_SHIFT, KeyEvent.VK_CONTROL, KeyEvent.VK_ALT, KeyEvent.VK_ALT_GRAPH, KeyEvent.VK_META -> { }
            default -> input(owner, KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow(), true);
        }
    }

    private static void input(Window owner, Window window, boolean keyboard) {
        if (!(window instanceof RootPaneContainer root)) return;
        for (Window current = window; current != null; current = current.getOwner()) {
            if (current == owner) {
                setKeyboard(root.getRootPane(), keyboard);
                return;
            }
        }
    }

    static void setKeyboard(JRootPane root, boolean keyboard) {
        if (usesKeyboard(root) == keyboard) return;
        root.putClientProperty(FocusCue.class, keyboard);
        Component focus = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
        if (focus != null && SwingUtilities.isDescendingFrom(focus, root)) {
            focus.repaint();
            if (focus instanceof JComponent component
                    && component.getClientProperty(OUTLINE_HOST) instanceof JComponent host) host.repaint();
        }
    }
}

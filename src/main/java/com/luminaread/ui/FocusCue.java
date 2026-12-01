package com.luminaread.ui;

import javax.swing.JComponent;
import javax.swing.JRootPane;
import javax.swing.RootPaneContainer;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.KeyboardFocusManager;
import java.awt.Window;
import java.awt.event.KeyEvent;

/** Controls the focus outline while leaving Swing's focus and key bindings in place. */
final class FocusCue {
    private FocusCue() {}

    static boolean visible(JComponent component) {
        return component.isFocusOwner() && !component.isPaintingForPrint() && usesKeyboard(component);
    }

    private static boolean usesKeyboard(JComponent component) {
        JRootPane root = SwingUtilities.getRootPane(component);
        return root == null || root.getClientProperty(FocusCue.class) != Boolean.FALSE;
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
        if (focus != null && SwingUtilities.isDescendingFrom(focus, root)) focus.repaint();
    }
}

package com.luminaread.ui;

import javax.swing.JButton;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.event.ChangeListener;
import java.awt.AWTEvent;
import java.awt.Component;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.AWTEventListener;
import java.awt.event.HierarchyEvent;
import java.awt.event.HierarchyListener;
import java.awt.event.MouseEvent;

/** Recomputes one hover target from the pointer, including after a viewport moves. */
final class HoverTracker implements AWTEventListener {
    interface Target {
        void setHovered(boolean hovered);
    }

    private final Window window;
    private final KeyEventDispatcher keyboard;
    private final ChangeListener scrolled = event -> refreshSoon();
    private final Timer pointerCheck = new Timer(85, event -> refreshPointer());
    private final HierarchyListener hidden = event -> {
        if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !event.getComponent().isShowing()) {
            clear();
            refreshSoon();
        }
    };
    private Component target;
    private JButton button;
    private JViewport viewport;
    private boolean attached;
    private boolean pending;

    HoverTracker(Window window) {
        this.window = window;
        keyboard = event -> {
            FocusCue.keyPressed(window, event);
            return false;
        };
    }

    void attach() {
        if (attached) return;
        attached = true;
        Toolkit.getDefaultToolkit().addAWTEventListener(this,
                AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyboard);
    }

    void detach() {
        if (!attached) return;
        attached = false;
        Toolkit.getDefaultToolkit().removeAWTEventListener(this);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyboard);
        clear();
    }

    @Override public void eventDispatched(AWTEvent event) {
        if (!(event instanceof MouseEvent mouse)) return;
        Component source = mouse.getComponent();
        if (mouse.getID() == MouseEvent.MOUSE_PRESSED) FocusCue.pointerPressed(window, source);
        if (source != window && (source == null || SwingUtilities.getWindowAncestor(source) != window)) {
            clear();
            return;
        }
        switch (mouse.getID()) {
            case MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_DRAGGED,
                    MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED ->
                    update(mouse.getLocationOnScreen());
            case MouseEvent.MOUSE_EXITED, MouseEvent.MOUSE_WHEEL -> refreshSoon();
            default -> { }
        }
    }

    void refreshSoon() {
        if (!attached || pending) return;
        pending = true;
        SwingUtilities.invokeLater(() -> {
            pending = false;
            refreshPointer();
        });
    }

    private void refreshPointer() {
        if (!attached || !window.isShowing()) return;
        var pointer = MouseInfo.getPointerInfo();
        if (pointer == null) clear();
        else update(pointer.getLocation());
    }

    void clear() {
        pointerCheck.stop();
        setTarget(null);
        setButton(null);
        watchViewport(null);
    }

    private void update(Point screenPoint) {
        if (!window.isShowing() || !window.isFocused()) {
            clear();
            return;
        }
        Point local = new Point(screenPoint);
        SwingUtilities.convertPointFromScreen(local, window);
        Component leaf = SwingUtilities.getDeepestComponentAt(window, local.x, local.y);
        setTarget(targetOf(leaf));
        setButton(leaf instanceof JButton candidate && candidate.isRolloverEnabled() ? candidate : null);
        watchViewport(leaf instanceof JViewport pane ? pane
                : (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, leaf));
        if (target != null || button != null) {
            if (!pointerCheck.isRunning()) pointerCheck.start();
        } else {
            pointerCheck.stop();
        }
    }

    static Component targetAt(Component root, Point point) {
        return targetOf(SwingUtilities.getDeepestComponentAt(root, point.x, point.y));
    }

    private static Component targetOf(Component child) {
        while (child != null && !(child instanceof Target)) child = child.getParent();
        return child;
    }

    private void setTarget(Component next) {
        if (next == target) return;
        if (target instanceof Target old) {
            target.removeHierarchyListener(hidden);
            old.setHovered(false);
        }
        target = next;
        if (target instanceof Target active) {
            target.addHierarchyListener(hidden);
            active.setHovered(true);
        }
    }

    private void setButton(JButton next) {
        if (button == next) return;
        if (button != null) button.getModel().setRollover(false);
        button = next;
        if (button != null && button.isEnabled()) button.getModel().setRollover(true);
    }

    private void watchViewport(JViewport next) {
        if (viewport == next) return;
        if (viewport != null) viewport.removeChangeListener(scrolled);
        viewport = next;
        if (viewport != null) viewport.addChangeListener(scrolled);
    }
}

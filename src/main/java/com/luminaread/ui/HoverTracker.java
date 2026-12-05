package com.luminaread.ui;

import javax.swing.JButton;
import javax.swing.JFrame;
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
import java.awt.event.WindowEvent;

/** Tracks the pointer over the active LuminaRead window and its dialogs. */
final class HoverTracker implements AWTEventListener {
    interface Target {
        void setHovered(boolean hovered);
        void clearHover();
    }

    private final JFrame window;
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

    HoverTracker(JFrame window) {
        this.window = window;
        keyboard = event -> {
            FocusCue.keyPressed(window, event);
            return false;
        };
    }

    void attach() {
        if (attached) return;
        attached = true;
        window.getRootPane().putClientProperty(HoverTracker.class, this);
        Toolkit.getDefaultToolkit().addAWTEventListener(this,
                AWTEvent.MOUSE_EVENT_MASK | AWTEvent.MOUSE_MOTION_EVENT_MASK | AWTEvent.MOUSE_WHEEL_EVENT_MASK
                        | AWTEvent.COMPONENT_EVENT_MASK | AWTEvent.CONTAINER_EVENT_MASK
                        | AWTEvent.WINDOW_FOCUS_EVENT_MASK);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(keyboard);
        refreshSoon();
    }

    void detach() {
        if (!attached) return;
        attached = false;
        Toolkit.getDefaultToolkit().removeAWTEventListener(this);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(keyboard);
        clear();
        window.getRootPane().putClientProperty(HoverTracker.class, null);
    }

    @Override public void eventDispatched(AWTEvent event) {
        if (!(event.getSource() instanceof Component source)) return;
        Window sourceWindow = windowOf(source);
        if (event instanceof WindowEvent focus) {
            if (owns(sourceWindow)) {
                if (focus.getID() == WindowEvent.WINDOW_LOST_FOCUS) clear();
                refreshSoon();
            }
            return;
        }
        if (!(event instanceof MouseEvent mouse)) {
            if (owns(sourceWindow)) refreshSoon();
            return;
        }
        if (mouse.getID() == MouseEvent.MOUSE_PRESSED) FocusCue.pointerPressed(window, source);
        Window focused = focusedWindow();
        if (focused == null || sourceWindow != focused) {
            clear();
            return;
        }
        switch (mouse.getID()) {
            case MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_ENTERED, MouseEvent.MOUSE_DRAGGED,
                    MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED ->
                    update(focused, mouse.getLocationOnScreen());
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
        Window focused = focusedWindow();
        var pointer = focused == null ? null : MouseInfo.getPointerInfo();
        if (pointer == null) clear();
        else update(focused, pointer.getLocation());
    }

    private Window focusedWindow() {
        Window focused = KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusedWindow();
        return attached && owns(focused) && focused.isShowing() && focused.isEnabled() ? focused : null;
    }

    private boolean owns(Window candidate) {
        for (Window owner = candidate; owner != null; owner = owner.getOwner()) {
            if (owner == window) return true;
        }
        return false;
    }

    private void clear() {
        pointerCheck.stop();
        if (target instanceof Target active) active.clearHover();
        setTarget(null);
        if (button != null) HoverEffect.installedOn(button).clear();
        setButton(null);
        watchViewport(null);
    }

    private void update(Window focused, Point screenPoint) {
        Point local = new Point(screenPoint);
        SwingUtilities.convertPointFromScreen(local, focused);
        Component leaf = SwingUtilities.getDeepestComponentAt(focused, local.x, local.y);
        setTarget(targetOf(leaf));
        setButton(leaf instanceof JButton candidate && candidate.isRolloverEnabled() && candidate.isEnabled()
                && HoverEffect.installedOn(candidate) != null ? candidate : null);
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
        return child != null && child.isEnabled() ? child : null;
    }

    static float buttonHoverStrength(JButton button) {
        Window window = windowOf(button);
        for (Window owner = window; owner != null; owner = owner.getOwner()) {
            if (owner instanceof JFrame frame
                    && frame.getRootPane().getClientProperty(HoverTracker.class) instanceof HoverTracker) {
                return HoverEffect.installedOn(button).strength();
            }
        }
        return button.getModel().isRollover() && (window == null || window.isFocused()) ? 1f : 0f;
    }

    private static Window windowOf(Component component) {
        return component instanceof Window window ? window : SwingUtilities.getWindowAncestor(component);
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
        if (button != null) {
            button.removeHierarchyListener(hidden);
            HoverEffect.installedOn(button).setHovered(false);
        }
        button = next;
        if (button != null) {
            button.addHierarchyListener(hidden);
            HoverEffect.installedOn(button).setHovered(true);
        }
    }

    private void watchViewport(JViewport next) {
        if (viewport == next) return;
        if (viewport != null) viewport.removeChangeListener(scrolled);
        viewport = next;
        if (viewport != null) viewport.addChangeListener(scrolled);
    }
}

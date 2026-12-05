package com.luminaread.ui;

import org.junit.jupiter.api.Test;

import javax.swing.SwingUtilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class HoverEffectTest {
    @Test
    void themedButtonKeepsOneHoverEffectAcrossThemesAndClearsItImmediately() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var surface = new MotionSurface();
            var button = ModernUiFactory.createFlatButton("Читать", ThemePalette.byId("DAY_PAPER"));
            surface.add(button);
            surface.addNotify();
            try {
                HoverEffect effect = HoverEffect.installedOn(button);
                effect.setHovered(true);
                assertEquals(1f, effect.strength());

                ModernUiFactory.styleFlatButton(button, ThemePalette.byId("AMOLED_DARK"));
                assertSame(effect, HoverEffect.installedOn(button));
                surface.setAnimationsEnabled(true);
                effect.clear();
                assertEquals(0f, effect.strength());
            } finally {
                surface.removeNotify();
            }
        });
    }

    @Test
    void standaloneThemedButtonKeepsNativeRollover() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var button = ModernUiFactory.createFlatButton("Читать", ThemePalette.byId("DAY_PAPER"));
            button.getModel().setRollover(true);
            assertEquals(1f, HoverTracker.buttonHoverStrength(button));
            button.getModel().setRollover(false);
            assertEquals(0f, HoverTracker.buttonHoverStrength(button));
        });
    }
}

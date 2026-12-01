package com.luminaread.ui;

import java.awt.Color;

final class UiColors {
    private UiColors() {}

    static Color mix(Color base, Color tint, double amount) {
        return new Color(
                channel(base.getRed(), tint.getRed(), amount),
                channel(base.getGreen(), tint.getGreen(), amount),
                channel(base.getBlue(), tint.getBlue(), amount));
    }

    private static int channel(int base, int tint, double amount) {
        return (int) Math.round(base + (tint - base) * amount);
    }

    static double contrast(Color first, Color second) {
        double a = luminance(first);
        double b = luminance(second);
        return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    }

    static Color contrastingText(Color background) {
        return contrast(Color.WHITE, background) > contrast(Color.BLACK, background) ? Color.WHITE : Color.BLACK;
    }

    static Color withContrast(Color color, Color fallback, double ratio, Color... backgrounds) {
        for (int step = 0; step < 10; step++) {
            Color candidate = mix(color, fallback, step / 10.0);
            boolean readable = true;
            for (Color background : backgrounds) {
                if (contrast(candidate, background) < ratio) {
                    readable = false;
                    break;
                }
            }
            if (readable) return candidate;
        }
        return fallback;
    }

    private static double luminance(Color color) {
        return 0.2126 * linear(color.getRed()) + 0.7152 * linear(color.getGreen()) + 0.0722 * linear(color.getBlue());
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}

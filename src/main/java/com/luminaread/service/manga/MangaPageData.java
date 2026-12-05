package com.luminaread.service.manga;

import com.luminaread.service.offline.ChapterStore;
import com.luminaread.util.ImageSizeGuard;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

public final class MangaPageData {
    private static final int MAX_STRIP_HEIGHT = 32_768;

    private MangaPageData() {}

    public static byte[] encode(BufferedImage image) throws IOException {
        if (image == null) return null;
        var bytes = new ByteArrayOutputStream();
        var bounded = new OutputStream() {
            @Override public void write(int value) throws IOException {
                checkCapacity(1);
                bytes.write(value);
            }

            @Override public void write(byte[] buffer, int offset, int length) throws IOException {
                checkCapacity(length);
                bytes.write(buffer, offset, length);
            }

            private void checkCapacity(int length) throws IOException {
                if (length > ChapterStore.MAX_PART_BYTES - bytes.size()) {
                    throw new IOException("Страница превышает допустимый размер.");
                }
            }
        };
        if (!ImageIO.write(image, "png", bounded)) throw new IOException("Не удалось записать изображение страницы.");
        return bytes.toByteArray();
    }

    public static BufferedImage decode(byte[] bytes) throws IOException {
        return decode(bytes, ChapterStore.MAX_PART_BYTES);
    }

    public static BufferedImage decode(byte[] bytes, int maxBytes) throws IOException {
        if (bytes == null || bytes.length > maxBytes
                || ImageSizeGuard.inspect(bytes, MAX_STRIP_HEIGHT) != ImageSizeGuard.Result.ACCEPTABLE) {
            throw new IOException("Изображение страницы недоступно, повреждено или превышает допустимый размер.");
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
        if (image == null) throw new IOException("Не удалось прочитать изображение страницы.");
        return image;
    }
}

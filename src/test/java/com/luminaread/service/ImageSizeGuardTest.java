package com.luminaread.service;

import com.luminaread.service.manga.MangaLibClient;
import com.luminaread.service.manga.MangaPageData;
import com.luminaread.util.ImageSizeGuard;
import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32;
import static org.junit.jupiter.api.Assertions.*;

class ImageSizeGuardTest {
    @Test void rejectsHugePngBeforeDecodingButKeepsNormalImages() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), "png", out);
        byte[] normal = out.toByteArray();
        assertEquals(ImageSizeGuard.Result.ACCEPTABLE, ImageSizeGuard.inspect(normal));
        assertEquals(2, new MediaCacheService().decodeBytes(normal).getWidth());

        byte[] huge = withDimensions(normal, 6000, 6000);
        assertEquals(ImageSizeGuard.Result.TOO_LARGE, ImageSizeGuard.inspect(huge));
        assertNull(new MediaCacheService().decodeBytes(huge));
        assertNull(MediaCacheService.tryDecodeWithSips(huge));
    }

    @Test void decodesTallMangaStripsWithinTheExistingPixelBudget() throws Exception {
        var source = new BufferedImage(8, 17_400, BufferedImage.TYPE_BYTE_GRAY);
        byte[] strip = MangaPageData.encode(source);
        assertEquals(ImageSizeGuard.Result.TOO_LARGE, ImageSizeGuard.inspect(strip));
        assertEquals(17_400, MangaPageData.decode(strip).getHeight());
        assertThrows(IOException.class, () -> MangaPageData.decode(withDimensions(strip, 1500, 17_400)));
        assertThrows(IOException.class, () -> MangaPageData.decode(withDimensions(strip, 8, 32_769)));
    }

    @Test void onlineMangaPagesUseCdnFailoverAndDoNotEnterTheCoverCache() throws Exception {
        String primaryServer = "https://img3.cdnrulib.link";
        String mirrorServer = "https://img3.cdnlibs.org";
        String pagePath = "/chapter/page.png?size=large";
        String primary = primaryServer + pagePath;
        String mirror = mirrorServer + pagePath;
        byte[] strip = MangaPageData.encode(new BufferedImage(8, 17_400, BufferedImage.TYPE_BYTE_GRAY));
        var requests = new ArrayList<String>();
        var media = new MediaCacheService() {
            @Override public byte[] downloadImageBytes(String url, String referer) {
                requests.add(url);
                return mirror.equals(url) ? strip : null;
            }
        };
        var client = new MangaLibClient() {
            @Override public List<String> getKnownImageServers() { return List.of(primaryServer, mirrorServer); }
        };
        IMangaService manga = new MangaService(client, null, null, null, media);

        BufferedImage page = manga.loadMangaPageCached(primary);
        assertNotNull(page);
        assertEquals(17_400, page.getHeight());
        assertSame(page, manga.loadMangaPageCached(primary));
        assertEquals(List.of(primary, mirror), requests);

        assertNull(manga.loadImageCached(primary));
        media.clearMemoryCache();
        BufferedImage reloaded = manga.loadMangaPageCached(primary);
        assertNotNull(reloaded);
        assertNotSame(page, reloaded);
    }

    private static byte[] withDimensions(byte[] png, int width, int height) {
        byte[] resized = png.clone();
        ByteBuffer.wrap(resized).putInt(16, width).putInt(20, height);
        CRC32 crc = new CRC32();
        crc.update(resized, 12, 17);
        ByteBuffer.wrap(resized).putInt(29, (int) crc.getValue());
        return resized;
    }

    @Test void cacheEvictsByTotalPixelsAndClearsAccounting() throws Exception {
        var image = new BufferedImage(3000, 3000, BufferedImage.TYPE_BYTE_GRAY);
        var cache = new MediaCacheService() {
            @Override public BufferedImage downloadAndDecode(String url, String referer) { return image; }
        };
        for (int i = 0; i < 5; i++) cache.loadImageCached("https://example.com/" + i, java.util.List.of());
        var field = MediaCacheService.class.getDeclaredField("cachedPixels");
        field.setAccessible(true);
        assertEquals(27_000_000L, field.getLong(cache));
        cache.clearMemoryCache();
        assertEquals(0, field.getLong(cache));
    }

    @Test void identifiesFormatsWithoutAnInstalledReaderAsUnverified() throws Exception {
        byte[] unknown = {1, 2, 3, 4};
        assertEquals(ImageSizeGuard.Result.UNKNOWN, ImageSizeGuard.inspect(unknown));
        assertNull(new MediaCacheService().decodeBytes(unknown));
        assertNull(MediaCacheService.tryDecodeWithSips(unknown));
    }
}

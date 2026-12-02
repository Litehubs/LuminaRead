package com.luminaread.util;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.util.zip.ZipException;

/** Bounds the index before ZipFile allocates memory for it. */
public final class ZipDirectory {
    private static final int END_BYTES = 22;
    private static final int LOCATOR_BYTES = 20;
    private static final int MAX_DIRECTORY_BYTES = 16 * 1024 * 1024;

    private ZipDirectory() {}

    public static void check(Path path, int maxEntries) throws IOException {
        try (var file = FileChannel.open(path)) {
            long size = file.size();
            int length = (int) Math.min(size, END_BYTES + 0xffff);
            long start = size - length;
            ByteBuffer tail = read(file, start, length);
            for (int i = length - END_BYTES; i >= 0; i--) {
                if (tail.getInt(i) == 0x06054b50) {
                    // ZipFile may accept an end record followed by padding. Reject an ambiguous second index.
                    if (i + END_BYTES + unsignedShort(tail, i + 20) != length) throw invalid();
                    checkEnd(file, tail, i, start + i, maxEntries);
                    return;
                }
            }
            throw invalid();
        }
    }

    private static void checkEnd(FileChannel file, ByteBuffer tail, int index, long end, int limit) throws IOException {
        if (tail.getInt(index + 4) != 0) throw invalid();
        int entries = unsignedShort(tail, index + 10);
        if (unsignedShort(tail, index + 8) != entries) throw invalid();
        long bytes = Integer.toUnsignedLong(tail.getInt(index + 12));
        long offset = Integer.toUnsignedLong(tail.getInt(index + 16));
        // A ZIP64 locator can be present even when the legacy values fit.
        if (end >= LOCATOR_BYTES) {
            var locator = read(file, end - LOCATOR_BYTES, LOCATOR_BYTES);
            if (locator.getInt(0) == 0x07064b50) {
                if (locator.getInt(4) != 0 || locator.getInt(16) != 1) throw invalid();
                long zip64End = locator.getLong(8);
                if (zip64End < 0 || zip64End > end - LOCATOR_BYTES - 56) throw invalid();
                var record = read(file, zip64End, 56);
                if (record.getInt(0) != 0x06064b50 || record.getLong(4) < 44
                        || record.getLong(4) != end - LOCATOR_BYTES - zip64End - 12
                        || record.getLong(16) != 0 || record.getLong(24) != record.getLong(32)) throw invalid();
                long zip64Entries = record.getLong(32);
                long zip64Bytes = record.getLong(40);
                long zip64Offset = record.getLong(48);
                if (entries != 0xffff && entries != zip64Entries
                        || bytes != 0xffffffffL && bytes != zip64Bytes
                        || offset != 0xffffffffL && offset != zip64Offset) throw invalid();
                checkBounds(zip64End, zip64Offset, zip64Bytes, zip64Entries, limit);
                return;
            }
        }
        checkBounds(end, offset, bytes, entries, limit);
    }

    private static void checkBounds(long end, long offset, long bytes, long entries, int limit) throws ZipException {
        if (offset < 0 || bytes < 0 || bytes > end || offset > end - bytes || entries < 0) throw invalid();
        if (bytes > MAX_DIRECTORY_BYTES || entries > limit) {
            throw new ZipException("Оглавление ZIP превышает допустимый размер или содержит слишком много записей.");
        }
    }

    private static int unsignedShort(ByteBuffer data, int offset) {
        return Short.toUnsignedInt(data.getShort(offset));
    }

    private static ByteBuffer read(FileChannel file, long offset, int length) throws IOException {
        ByteBuffer result = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
        while (result.hasRemaining()) {
            if (file.read(result, offset + result.position()) < 0) throw invalid();
        }
        return result.flip();
    }

    private static ZipException invalid() {
        return new ZipException("Некорректное оглавление ZIP.");
    }
}

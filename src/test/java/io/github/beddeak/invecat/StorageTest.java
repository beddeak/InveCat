package io.github.beddeak.invecat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

class StorageTest {
    private static String frame(int count, int length, int extra) {
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(9 + extra)
                .put((byte) 1).putInt(count).putInt(length).array());
    }

    @Test void checksCountBeforeReadingStacks() {
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(Integer.MAX_VALUE, 0, 0), 41, 43));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(-1, 0, 0), 41));
    }

    @Test void rejectsInvalidLengthsAndTrailingBytes() {
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(1, -1, 0), 1));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(1, 1, 0), 1));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(1, 0, 1), 1));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(frame(2, 0, 0), 2));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode("corrupt_data", 1));
        assertThrows(IllegalArgumentException.class, () -> ItemFrame.decode(null, 1));
    }

    @Test void acceptsEmptySlotAndBoundedItem() {
        assertEquals(9, ItemFrame.decode(frame(1, 0, 0), 1).length);
        assertEquals(12, ItemFrame.decode(frame(1, 3, 3), 1).length);
    }

    @Test void replacesCompleteFileAndPreservesUnicode(@TempDir Path dir) throws Exception {
        Path data = dir.resolve("plugin/data.yml");
        AtomicFiles.write(data, "처음");
        AtomicFiles.write(data, "다음");
        assertEquals("다음", Files.readString(data));
        try (var files = Files.list(data.getParent())) { assertEquals(1, files.count()); }
    }

    @Test void failedMoveCleansUpTempWithoutRemovingOldFiles(@TempDir Path dir) throws Exception {
        Path target = Files.createDirectory(dir.resolve("data.yml"));
        Path old = Files.writeString(target.resolve("keep"), "old");
        assertThrows(IOException.class, () -> AtomicFiles.write(target, "new"));
        assertEquals("old", Files.readString(old));
        try (var files = Files.list(dir)) { assertEquals(1, files.count()); }
    }
}

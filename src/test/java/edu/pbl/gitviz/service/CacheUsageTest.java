package edu.pbl.gitviz.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 设置页"当前缓存占用"的显示口径（#19、§2.2.7 ④）。 */
class CacheUsageTest {

    @Test
    void bytesAreShownInReadableUnits() {
        assertEquals("0 B", CacheUsage.formatBytes(0));
        assertEquals("512 B", CacheUsage.formatBytes(512));
        assertEquals("1.0 KB", CacheUsage.formatBytes(1024));
        assertEquals("1.5 MB", CacheUsage.formatBytes(1024L * 1024L * 3L / 2L));
        assertEquals("2.0 GB", CacheUsage.formatBytes(2L * 1024L * 1024L * 1024L));
    }

    @Test
    void theSummaryMentionsBothTheSizeAndTheRepositoryCount() {
        assertEquals("没有缓存", new CacheUsage(0, 0).describe());
        assertTrue(new CacheUsage(0, 0).isEmpty());
        assertEquals("共 1.0 KB（2 个仓库）", new CacheUsage(2, 1024).describe());
        assertFalse(new CacheUsage(1, 512).isEmpty());
    }

    @Test
    void negativeNumbersAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new CacheUsage(-1, 0));
        assertThrows(IllegalArgumentException.class, () -> new CacheUsage(0, -1));
    }
}

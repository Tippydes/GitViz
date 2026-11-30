package edu.pbl.gitviz.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DataDirectoryTest {

    @TempDir
    Path temp;

    @Test
    void staleTempFilesAreRemovedIncludingPerRepositoryCacheDirectories() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("data"));
        data.createIfMissing();
        // 真实布局是 cache/{repoId}/commits.csv.tmp，位于数据目录下第 3 层
        Path cache = Files.createDirectories(data.path().resolve("cache").resolve("a1b2c3"));
        Path staleInCache = Files.writeString(cache.resolve("commits.csv.tmp"), "写了一半");
        Path keptInCache = Files.writeString(cache.resolve("commits.csv"), "完整内容");
        Path staleInRoot = Files.writeString(data.path().resolve("repositories.json.tmp"), "写了一半");

        assertEquals(2, data.deleteStaleTempFiles(), "两个残留 .tmp 都应被清掉");

        assertFalse(Files.exists(staleInCache), "cache/{repoId}/ 下的 .tmp 不能漏掉");
        assertFalse(Files.exists(staleInRoot));
        assertTrue(Files.exists(keptInCache), "正常文件不能被删");
    }

    @Test
    void cleanupOnAMissingDirectoryIsHarmless() throws IOException {
        DataDirectory data = new DataDirectory(temp.resolve("不存在"));

        assertEquals(0, data.deleteStaleTempFiles());
    }

    @Test
    void writeProbeSucceedsWithoutLeavingProbeFileAndFailsWhenDirectoryMissing() throws IOException {
        DataDirectory writable = new DataDirectory(temp.resolve("writable"));
        writable.createIfMissing();

        writable.probeWritable();

        try (var files = Files.list(writable.path())) {
            assertEquals(0, files.count(), "写入探测完成后不应残留探测文件");
        }
        assertEquals(writable.path().resolve("app.lock"), writable.lockFile());
        assertEquals(writable.path().resolve("logs"), writable.logsDirectory());

        DataDirectory missing = new DataDirectory(temp.resolve("missing"));
        assertThrows(IOException.class, missing::probeWritable);
    }
}

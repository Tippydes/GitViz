package edu.pbl.gitviz.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AtomicFileWriterTest {

    @TempDir
    Path temp;

    private final AtomicFileWriter writer = new AtomicFileWriter();

    @Test
    void writesUtf8WithoutBom() throws IOException {
        Path target = temp.resolve("repositories.json");

        writer.write(target, "{\"名称\":\"中文仓库\"}\n");

        byte[] bytes = Files.readAllBytes(target);
        assertFalse(bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF, "JSON 文件不能带 BOM");
        assertEquals("{\"名称\":\"中文仓库\"}\n", new String(bytes, StandardCharsets.UTF_8));
        assertFalse(Files.exists(AtomicFileWriter.tempFileFor(target)), "正常结束后不应留下 .tmp");
    }

    @Test
    void rewritingKeepsThePreviousVersionInTheBackupFile() throws IOException {
        Path target = temp.resolve("repositories.json");
        writer.write(target, "第一版");
        writer.write(target, "第二版");

        assertEquals("第二版", Files.readString(target, StandardCharsets.UTF_8));
        assertEquals("第一版", Files.readString(AtomicFileWriter.backupFileFor(target), StandardCharsets.UTF_8),
                ".bak 保存的是上一个完整版本，用于文件损坏时恢复");
    }

    @Test
    void aCrashBetweenTempAndMoveLeavesTheOldTargetAndStartupCleansTheTempFile() throws IOException {
        Path target = temp.resolve("repositories.json");
        writer.write(target, "旧版本");
        byte[] oldContent = Files.readAllBytes(target);

        // 模拟“写完 .tmp、还没移动”就被中断：原文件必须仍是完整的旧版本
        Files.writeString(AtomicFileWriter.tempFileFor(target), "写了一半的新版本", StandardCharsets.UTF_8);

        assertArrayEquals(oldContent, Files.readAllBytes(target), "中断后目标文件不能变成半成品");

        int deleted = new DataDirectory(temp).deleteStaleTempFiles();

        assertEquals(1, deleted);
        assertFalse(Files.exists(AtomicFileWriter.tempFileFor(target)), "下次启动时应清理残留的 .tmp");
        assertArrayEquals(oldContent, Files.readAllBytes(target));
    }

    @Test
    void createsMissingParentDirectories() throws IOException {
        Path target = temp.resolve("cache").resolve("repo-id").resolve("meta.json");

        writer.write(target, "{}");

        assertTrue(Files.exists(target));
    }
}

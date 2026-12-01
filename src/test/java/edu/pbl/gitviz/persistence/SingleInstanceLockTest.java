package edu.pbl.gitviz.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SingleInstanceLockTest {

    @TempDir
    Path temp;

    @Test
    void acquiresEmptyLockFileRejectsSecondInstanceAndReleasesOnClose() throws IOException {
        Path lockFile = temp.resolve("app.lock");

        try (SingleInstanceLock first = SingleInstanceLock.tryAcquire(lockFile).orElseThrow()) {
            assertTrue(first.isHeld());
            assertTrue(Files.exists(lockFile));
            assertEquals(0L, Files.size(lockFile), "app.lock 内容应保持为空（§3.2 表 7）");

            Optional<SingleInstanceLock> second = SingleInstanceLock.tryAcquire(lockFile);
            assertTrue(second.isEmpty(), "已有实例持有锁时，第二个实例应获取失败");
        }

        try (SingleInstanceLock afterRelease = SingleInstanceLock.tryAcquire(lockFile).orElseThrow()) {
            assertTrue(afterRelease.isHeld());
            assertTrue(Files.exists(lockFile));
        }
    }

    @Test
    void throwsIoExceptionInsteadOfContentionWhenLockPathCannotBeOpened() throws IOException {
        Path fileAsParent = Files.writeString(temp.resolve("not-a-dir"), "x", StandardCharsets.UTF_8);
        Path impossibleLock = fileAsParent.resolve("app.lock");

        assertThrows(IOException.class, () -> SingleInstanceLock.tryAcquire(impossibleLock),
                "路径无法打开应抛出 IOException 供上层进入只读模式，不能误判为程序已在运行");
    }

    @Test
    void clearsStrayBytesFromLockFileOnAcquire() throws IOException {
        Path lockFile = Files.writeString(temp.resolve("app.lock"), "stray", StandardCharsets.UTF_8);

        try (SingleInstanceLock acquired = SingleInstanceLock.tryAcquire(lockFile).orElseThrow()) {
            assertTrue(acquired.isHeld());
            assertEquals(0L, Files.size(lockFile), "获取锁后应确保 app.lock 内容为空");
        }
    }
}

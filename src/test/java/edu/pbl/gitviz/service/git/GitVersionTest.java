package edu.pbl.gitviz.service.git;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitVersionTest {

    @Test
    void parsesTheWindowsSuffix() {
        assertEquals(new GitVersion(2, 45, 1), GitVersion.parse("git version 2.45.1.windows.1"));
    }

    @Test
    void parsesAThreePartVersionWithADistributionSuffix() {
        assertEquals(new GitVersion(2, 30, 2), GitVersion.parse("git version 2.30.2 (Apple Git-130)"));
    }

    @Test
    void parsesAVersionWithoutAPatchNumber() {
        assertEquals(new GitVersion(2, 31, 0), GitVersion.parse("git version 2.31"));
    }

    @Test
    void ignoresSurroundingWhitespaceAndNewlines() {
        assertEquals(new GitVersion(2, 45, 0), GitVersion.parse("git version 2.45.0\n"));
    }

    @Test
    void requiresAtLeast231() {
        assertFalse(new GitVersion(2, 30, 2).isSupported());
        assertTrue(new GitVersion(2, 31, 0).isSupported());
        assertTrue(new GitVersion(2, 45, 1).isSupported());
        assertTrue(new GitVersion(3, 0, 0).isSupported());
    }

    @Test
    void comparesPatchLevelsToo() {
        assertTrue(new GitVersion(2, 31, 1).compareTo(new GitVersion(2, 31, 0)) > 0);
        assertTrue(new GitVersion(2, 32, 0).compareTo(new GitVersion(2, 31, 9)) > 0);
        assertEquals(0, new GitVersion(2, 31, 0).compareTo(GitVersion.MINIMUM));
    }

    @Test
    void rejectsOutputWithoutAVersionNumber() {
        assertThrows(IllegalArgumentException.class, () -> GitVersion.parse("fatal: git not found"));
        assertThrows(IllegalArgumentException.class, () -> GitVersion.parse(null));
    }

    @Test
    void displaysOnlyTheNumericVersion() {
        assertEquals("2.45.1", GitVersion.parse("git version 2.45.1.windows.1").toString());
        assertEquals("2.31.0", GitVersion.parse("git version 2.31").toString());
    }
}

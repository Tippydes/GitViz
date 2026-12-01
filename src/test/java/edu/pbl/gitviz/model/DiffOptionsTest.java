package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

class DiffOptionsTest {

    @Test
    void defaultsMatchTheDesign() {
        assertFalse(DiffOptions.DEFAULTS.ignoreWhitespace());
        assertEquals(3, DiffOptions.DEFAULTS.contextLines());
    }

    @Test
    void acceptsBoundaryContextLines() {
        assertEquals(0, new DiffOptions(false, 0).contextLines());
        assertEquals(10, new DiffOptions(false, 10).contextLines());
    }

    @Test
    void rejectsContextLinesOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> new DiffOptions(false, -1));
        assertThrows(IllegalArgumentException.class, () -> new DiffOptions(false, 11));
    }
}

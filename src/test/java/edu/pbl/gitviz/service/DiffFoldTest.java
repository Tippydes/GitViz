package edu.pbl.gitviz.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiffFoldTest {

    @Test
    void defaultThresholdMatchesTheDesign() {
        assertEquals(5000, DiffFold.DEFAULT_THRESHOLD_LINES);
    }

    @Test
    void doesNotCollapseAtExactlyTheThreshold() {
        assertFalse(DiffFold.shouldCollapse(5000, 5000));
    }

    @Test
    void collapsesOneLineOverTheThreshold() {
        assertTrue(DiffFold.shouldCollapse(5001, 5000));
    }

    @Test
    void collapsedNoticeTellsHowManyLinesAndWhatToDo() {
        assertEquals("差异较大（共 5001 行），点击展开", DiffFold.collapsedNotice(5001));
    }

    @Test
    void rejectsNegativeNumbers() {
        assertThrows(IllegalArgumentException.class, () -> DiffFold.shouldCollapse(-1, 5000));
        assertThrows(IllegalArgumentException.class, () -> DiffFold.shouldCollapse(10, -1));
    }
}

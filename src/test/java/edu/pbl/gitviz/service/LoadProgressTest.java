package edu.pbl.gitviz.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadProgressTest {

    @Test
    void totalIsUnknownUntilItIsCounted() {
        LoadProgress starting = LoadProgress.starting(LoadStep.VALIDATE);

        assertFalse(starting.hasTotal());
        assertEquals(-1, starting.total());
        // 总数未知时不要假装 0%：界面据此显示不确定态
        assertEquals(-1, starting.fraction());
    }

    @Test
    void fractionIsDoneOverTotal() {
        assertEquals(0.25, new LoadProgress(LoadStep.READ_COMMITS, 3, 12).fraction());
        assertEquals(1, new LoadProgress(LoadStep.READ_COMMITS, 12, 12).fraction());
    }

    @Test
    void fractionNeverExceedsOneEvenIfGitReportsMoreThanTheCountedTotal() {
        assertEquals(1, new LoadProgress(LoadStep.READ_COMMITS, 13, 12).fraction());
    }

    @Test
    void anEmptyStepIsAlreadyFinished() {
        assertEquals(1, new LoadProgress(LoadStep.READ_COMMITS, 0, 0).fraction());
    }

    @Test
    void rejectsNumbersThatMakeNoSense() {
        assertThrows(IllegalArgumentException.class, () -> new LoadProgress(LoadStep.VALIDATE, -1, 0));
        assertThrows(IllegalArgumentException.class, () -> new LoadProgress(LoadStep.VALIDATE, 0, -2));
        assertThrows(NullPointerException.class, () -> new LoadProgress(null, 0, 0));
    }
}

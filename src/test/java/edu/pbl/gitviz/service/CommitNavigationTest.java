package edu.pbl.gitviz.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CommitNavigationTest {

    private static final String C1 = "1".repeat(40);
    private static final String C2 = "2".repeat(40);
    private static final String C3 = "3".repeat(40);
    private static final String OUTSIDE = "9".repeat(40);
    private static final String OUTSIDE_2 = "8".repeat(40);

    @Test
    void movesPreviousAndNextAndDisablesBoundaries() {
        CommitNavigation nav = CommitNavigation.open(C1, List.of(C1, C2, C3));

        assertTrue(nav.isInSnapshot());
        assertEquals("第 1 / 3 条", nav.positionText());
        assertFalse(nav.canPrevious());
        assertTrue(nav.canNext());
        assertFalse(nav.canReturnToSnapshot());
        assertThrows(IllegalStateException.class, nav::previous);

        CommitNavigation second = nav.next();
        assertEquals(C2, second.currentHash());
        assertEquals("第 2 / 3 条", second.positionText());
        assertTrue(second.canPrevious());
        assertTrue(second.canNext());

        CommitNavigation last = second.next();
        assertEquals(C3, last.currentHash());
        assertEquals("第 3 / 3 条", last.positionText());
        assertTrue(last.canPrevious());
        assertFalse(last.canNext());
        assertThrows(IllegalStateException.class, last::next);
        assertEquals(C2, last.previous().currentHash());
    }

    @Test
    void snapshotOrderDoesNotChangeWhenCallerListIsModifiedLater() {
        List<String> mutableFilterResult = new ArrayList<>(List.of(C1, C2, C3));
        CommitNavigation nav = CommitNavigation.open(C2, mutableFilterResult);

        // 模拟进入 P5 后外部筛选条件变化，修改原列表
        mutableFilterResult.clear();
        mutableFilterResult.add(C3);

        assertEquals(List.of(C1, C2, C3), nav.snapshotHashes());
        assertEquals("第 2 / 3 条", nav.positionText());
        assertEquals(C1, nav.previous().currentHash());
        assertEquals(C3, nav.next().currentHash());
    }

    @Test
    void jumpingToParentOutsideSnapshotTracksOriginalCommitAndAllowsReturn() {
        CommitNavigation start = CommitNavigation.open(C2, List.of(C1, C2, C3));

        CommitNavigation parent1 = start.jumpToCommit(OUTSIDE);
        assertEquals(OUTSIDE, parent1.currentHash());
        assertFalse(parent1.isInSnapshot());
        assertEquals("不在当前筛选中（快照共 3 条）", parent1.positionText());
        assertFalse(parent1.canPrevious());
        assertFalse(parent1.canNext());
        assertTrue(parent1.canReturnToSnapshot());

        // 连续再点父提交的父提交，仍然能回到最初跳离快照时的那一条（C2）
        CommitNavigation parent2 = parent1.jumpToCommit(OUTSIDE_2);
        assertEquals(OUTSIDE_2, parent2.currentHash());
        assertTrue(parent2.canReturnToSnapshot());

        CommitNavigation returned = parent2.returnToSnapshot();
        assertEquals(C2, returned.currentHash());
        assertTrue(returned.isInSnapshot());
        assertEquals("第 2 / 3 条", returned.positionText());
        assertFalse(returned.canReturnToSnapshot());
    }

    @Test
    void jumpingToCommitInsideSnapshotUpdatesPositionAndLastSnapshotCommit() {
        CommitNavigation start = CommitNavigation.open(C1, List.of(C1, C2, C3));

        CommitNavigation jumpedIn = start.jumpToCommit(C3);
        assertTrue(jumpedIn.isInSnapshot());
        assertEquals("第 3 / 3 条", jumpedIn.positionText());

        CommitNavigation jumpedOut = jumpedIn.jumpToCommit(OUTSIDE);
        assertEquals(OUTSIDE, jumpedOut.currentHash());
        assertEquals(C3, jumpedOut.returnToSnapshot().currentHash());
    }

    @Test
    void singleCommitSnapshotDisablesBothPreviousAndNext() {
        CommitNavigation onlyOne = CommitNavigation.open(C1, List.of(C1));

        assertTrue(onlyOne.isInSnapshot());
        assertEquals("第 1 / 1 条", onlyOne.positionText());
        assertFalse(onlyOne.canPrevious());
        assertFalse(onlyOne.canNext());
        assertFalse(onlyOne.canReturnToSnapshot());
    }
}

package edu.pbl.gitviz.model;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 窗口状态（§3.4.2 表 10）：分隔比例的钳位。
 *
 * <p>界面上的分隔条可以拖到 0.3 以下（窄窗口布局把两栏的最小宽度放开了），
 * 退出时如果把这个值原样塞进 {@link WindowState}，构造器会抛异常，窗口状态与浏览目录一起丢掉。
 */
class WindowStateTest {

    @Test
    void aSplitBelowTheMinimumIsRaisedToTheMinimum() {
        assertEquals(WindowState.MIN_SPLIT, WindowState.clampSplit(0.1));
        assertEquals(WindowState.MIN_SPLIT, WindowState.clampSplit(0.0));
    }

    @Test
    void aSplitAboveTheMaximumIsLoweredToTheMaximum() {
        assertEquals(WindowState.MAX_SPLIT, WindowState.clampSplit(0.95));
        assertEquals(WindowState.MAX_SPLIT, WindowState.clampSplit(1.0));
    }

    @Test
    void aSplitInRangeIsKept() {
        assertEquals(0.65, WindowState.clampSplit(0.65));
        assertEquals(WindowState.MIN_SPLIT, WindowState.clampSplit(WindowState.MIN_SPLIT));
        assertEquals(WindowState.MAX_SPLIT, WindowState.clampSplit(WindowState.MAX_SPLIT));
    }

    @Test
    void anUnreadableSplitFallsBackToTheDefault() {
        assertEquals(WindowState.DEFAULT_SPLIT, WindowState.clampSplit(Double.NaN));
        assertEquals(WindowState.DEFAULT_SPLIT, WindowState.clampSplit(Double.POSITIVE_INFINITY));
    }

    @Test
    void theRecordItselfStillRejectsOutOfRangeValues() {
        // 钳位发生在写盘前，构造器的约束保持不变：读到坏文件时仍然会回退（SettingsStore）
        assertThrows(IllegalArgumentException.class,
                () -> new WindowState(null, null, 1280, 800, false, 0.1));
        assertThrows(IllegalArgumentException.class,
                () -> new WindowState(null, null, 1280, 800, false, 0.9));
    }
}

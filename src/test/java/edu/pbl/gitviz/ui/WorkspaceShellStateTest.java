package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.HeadInfo;
import edu.pbl.gitviz.service.CacheStatus;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 工作区外壳的纯逻辑：HEAD 胶囊文案与缓存状态圆点的语义色（spec 6.2）。
 *
 * <p>这两处都由 {@link WorkspaceView} 的静态方法算，界面只负责套样式类，
 * 因此不需要启动 JavaFX 工具包就能测。
 */
class WorkspaceShellStateTest {

    @Test
    void headPillShowsBranchNameAndShortHash() {
        HeadInfo head = new HeadInfo("8f3a21c0ffee1234567890abcdef1234567890ab", "refs/heads/main");
        assertEquals("HEAD：main · 8f3a21c", WorkspaceView.headPillText(head));
    }

    @Test
    void detachedHeadIsNamedExplicitly() {
        HeadInfo head = new HeadInfo("8f3a21c0ffee1234567890abcdef1234567890ab", null);
        assertEquals("HEAD：分离头指针 · 8f3a21c", WorkspaceView.headPillText(head));
    }

    @Test
    void shortHashShorterThanSevenStaysWhole() {
        HeadInfo head = new HeadInfo("abc12", "refs/heads/dev");
        assertEquals("HEAD：dev · abc12", WorkspaceView.headPillText(head));
    }

    @Test
    void cacheDotUsesSemanticColorPerKind() {
        assertEquals("is-hit", WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.HIT));
        assertEquals("is-build", WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.FULL_BUILD));
        assertEquals("is-build", WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.INCREMENTAL));
        assertEquals("is-rebuild", WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.REBUILT_CORRUPT));
        assertEquals("is-rebuild", WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.WRITE_FAILED));
    }

    @Test
    void cacheDotIsOmittedWhenThereIsNoCacheStory() {
        assertNull(WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.NONE));
        assertNull(WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.DISABLED));
        assertNull(WorkspaceView.cacheDotStyleClass(CacheStatus.Kind.SKIPPED));
    }
}

package edu.pbl.gitviz.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HistoryViewTest {

    @Test
    void bookmarkedSubjectsArePrefixedWithAStar() {
        assertEquals("★ 修复登录", UiSupport.commitSubjectText("修复登录", true));
        assertEquals("修复登录", UiSupport.commitSubjectText("修复登录", false));
        assertEquals("★ （无提交说明）", UiSupport.commitSubjectText("", true));
        assertEquals("（无提交说明）", UiSupport.commitSubjectText("", false));
    }
}

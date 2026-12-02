package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.Theme;
import javafx.scene.Parent;

import java.util.Objects;

/**
 * 主题与界面字号的统一入口（§2.2.7 ①、§3.4.2 表 9）。
 *
 * <p>做法有两处：在根节点上切换 {@code dark} 样式类（{@code gitviz.css} 里为它准备了整套深色变量），
 * 以及把 {@code -fx-font-size} 写成用户选择的字号。样式表其余字号用 {@code em} 表示，
 * 因此只改根节点的字号就能让整窗文字按比例缩放。
 *
 * <p>只在 JavaFX 应用线程使用。系统的深色 / 浅色偏好由 JavaFX 的
 * {@code Platform.getPreferences()} 提供（ADR-0001），{@link MainWindow} 读到后通过
 * {@link #setSystemDark(boolean)} 告知；读不到时按浅色处理。
 */
final class Appearance {

    static final String DARK_CLASS = "dark";

    private static final String STYLESHEET =
            Objects.requireNonNull(MainWindow.class.getResource("gitviz.css"), "gitviz.css").toExternalForm();

    private static Theme theme = Theme.SYSTEM;
    private static int fontSize = AppSettings.DEFAULT_FONT_SIZE;
    /** 系统是否使用深色模式；null 表示还没检测出来，按浅色处理。 */
    private static Boolean systemDark;
    private static boolean dark;

    private Appearance() {
    }

    /** 记录“跟随系统”的检测结果，并立即重算当前是否深色。 */
    static void setSystemDark(boolean value) {
        systemDark = value;
        recompute();
    }

    /** 应用新设置（主题、字号）；设置页保存后由 {@link MainWindow} 调用。 */
    static void update(Theme newTheme, int newFontSize) {
        theme = Objects.requireNonNull(newTheme, "theme");
        fontSize = newFontSize;
        recompute();
    }

    static boolean isDark() {
        return dark;
    }

    static int fontSize() {
        return fontSize;
    }

    private static void recompute() {
        dark = switch (theme) {
            case LIGHT -> false;
            case DARK -> true;
            case SYSTEM -> systemDark != null && systemDark;
        };
    }

    /** 把当前主题与字号应用到场景根节点（含各页面的根容器）。 */
    static void apply(Parent root) {
        applyClasses(root);
        root.setStyle("-fx-font-size: " + fontSize + "px;");
    }

    /**
     * 给对话框这类独立场景套上同样的样式表、主题与字号。
     * 对话框的根是 {@code DialogPane}，它能自己持有样式表。
     */
    static void style(Parent pane) {
        if (!pane.getStylesheets().contains(STYLESHEET)) {
            pane.getStylesheets().add(STYLESHEET);
        }
        apply(pane);
    }

    private static void applyClasses(Parent root) {
        root.getStyleClass().remove(DARK_CLASS);
        if (dark) {
            root.getStyleClass().add(DARK_CLASS);
        }
    }
}

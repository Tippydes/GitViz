package edu.pbl.gitviz.ui;

import edu.pbl.gitviz.model.AppSettings;
import edu.pbl.gitviz.model.StyleMode;
import edu.pbl.gitviz.model.Theme;
import edu.pbl.gitviz.model.ThemePalette;
import javafx.scene.Parent;

import java.util.List;
import java.util.Objects;

/**
 * 主题、风格模式、色板与界面字号的统一入口（§2.2.7 ①、§3.4.2 表 9）。
 *
 * <p>做法只有两件事：在根节点上切换样式类（{@code dark}、{@code gv-m3-standard} /
 * {@code gv-m3-expressive} 与 {@code gv-palette-*}），以及把 {@code -fx-font-size} 写成用户选择的字号。
 * 颜色由 {@code gitviz.css} 里预计算的静态色板类覆写语义令牌，样式表其余字号用 {@code em} 表示，
 * 因此只改根节点就能让整窗按比例缩放。就地换肤，不重建场景图、不重载样式表。
 *
 * <p>只在 JavaFX 应用线程使用。系统的深色 / 浅色偏好由 JavaFX 的
 * {@code Platform.getPreferences()} 提供（ADR-0001），{@link MainWindow} 读到后通过
 * {@link #setSystemDark(boolean)} 告知；读不到时按浅色处理。
 */
final class Appearance {

    static final String DARK_CLASS = "dark";
    static final String STANDARD_CLASS = "gv-m3-standard";
    static final String EXPRESSIVE_CLASS = "gv-m3-expressive";
    static final String PALETTE_COBALT_CLASS = "gv-palette-cobalt";
    static final String PALETTE_PINE_CLASS = "gv-palette-pine";
    static final String PALETTE_VIOLET_CLASS = "gv-palette-violet";
    static final String PALETTE_AMBER_CLASS = "gv-palette-amber";

    /** 由 {@link #applyClasses(Parent)} 统一管理的类：重算前先摘掉，避免多个风格 / 色板类叠加。 */
    private static final List<String> MANAGED_CLASSES = List.of(
            DARK_CLASS, STANDARD_CLASS, EXPRESSIVE_CLASS,
            PALETTE_COBALT_CLASS, PALETTE_PINE_CLASS, PALETTE_VIOLET_CLASS, PALETTE_AMBER_CLASS);

    private static final String STYLESHEET =
            Objects.requireNonNull(MainWindow.class.getResource("gitviz.css"), "gitviz.css").toExternalForm();

    private static Theme theme = Theme.SYSTEM;
    private static StyleMode styleMode = StyleMode.STANDARD;
    private static ThemePalette palette = ThemePalette.COBALT;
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

    /** 应用新设置（主题、风格模式、色板、字号）；设置页预览或保存后调用。 */
    static void update(Theme newTheme, StyleMode newStyleMode, ThemePalette newPalette, int newFontSize) {
        theme = Objects.requireNonNull(newTheme, "theme");
        styleMode = Objects.requireNonNull(newStyleMode, "styleMode");
        palette = Objects.requireNonNull(newPalette, "palette");
        fontSize = newFontSize;
        recompute();
    }

    static boolean isDark() {
        return dark;
    }

    static int fontSize() {
        return fontSize;
    }

    static StyleMode styleMode() {
        return styleMode;
    }

    static ThemePalette palette() {
        return palette;
    }

    /** 风格模式对应的根节点样式类（spec 5.3）。 */
    static String styleClass(StyleMode mode) {
        return switch (Objects.requireNonNull(mode, "mode")) {
            case STANDARD -> STANDARD_CLASS;
            case EXPRESSIVE -> EXPRESSIVE_CLASS;
        };
    }

    /** 预设色板对应的根节点样式类（spec 5.3）。 */
    static String paletteClass(ThemePalette value) {
        return switch (Objects.requireNonNull(value, "value")) {
            case COBALT -> PALETTE_COBALT_CLASS;
            case PINE -> PALETTE_PINE_CLASS;
            case VIOLET -> PALETTE_VIOLET_CLASS;
            case AMBER -> PALETTE_AMBER_CLASS;
        };
    }

    private static void recompute() {
        dark = switch (theme) {
            case LIGHT -> false;
            case DARK -> true;
            case SYSTEM -> systemDark != null && systemDark;
        };
    }

    /** 把当前主题、风格模式、色板与字号应用到场景根节点（含各页面的根容器）。 */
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
        root.getStyleClass().removeAll(MANAGED_CLASSES);
        if (dark) {
            root.getStyleClass().add(DARK_CLASS);
        }
        root.getStyleClass().add(styleClass(styleMode));
        root.getStyleClass().add(paletteClass(palette));
    }
}

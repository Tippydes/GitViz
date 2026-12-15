package edu.pbl.gitviz.delivery;

import javafx.application.Application;

/** 截图工具的启动入口（把 JavaFX 应用类与 Java 启动检查隔开）。 */
public final class ScreenshotLauncher {

    private ScreenshotLauncher() {
    }

    public static void main(String[] args) throws Exception {
        ScreenshotApp.prepare(args);
        Application.launch(ScreenshotApp.class, args);
    }
}

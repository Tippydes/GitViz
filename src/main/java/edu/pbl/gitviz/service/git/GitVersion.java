package edu.pbl.gitviz.service.git;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * git 的版本号（§2.2.1"Git 环境状态"）。
 *
 * <p>只关心主版本、次版本和修订号：{@code git version 2.45.1.windows.1}、{@code git version 2.31.0}、
 * {@code git version 2.30.2 (Apple Git-130)} 都能解析。
 *
 * <p>程序要求 Git ≥ 2.31，因为缓存构建用到的 {@code --diff-merges} 需要该版本（AGENTS.md"构建与测试"）。
 */
public record GitVersion(int major, int minor, int patch) implements Comparable<GitVersion> {

    /** 支持的最低版本。 */
    public static final GitVersion MINIMUM = new GitVersion(2, 31, 0);

    /**
     * 版本号：主.次[.修订]。{@code --version} 的输出可能在后面带发行版后缀（{@code .windows.1}、
     * {@code (Apple Git-130)}），所以只取第一段数字，不要求匹配整行。
     */
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)(?:\\.(\\d+))?");

    public GitVersion {
        if (major < 0 || minor < 0 || patch < 0) {
            throw new IllegalArgumentException("版本号不能为负: " + major + "." + minor + "." + patch);
        }
    }

    /**
     * 从 {@code git --version} 的输出解析版本。
     *
     * @throws IllegalArgumentException 输出里找不到版本号
     */
    public static GitVersion parse(String output) {
        Matcher matcher = VERSION.matcher(output == null ? "" : output);
        if (!matcher.find()) {
            throw new IllegalArgumentException("无法识别 Git 版本：" + output);
        }
        int patch = matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3));
        return new GitVersion(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)), patch);
    }

    /** 是否为程序支持的版本（≥ 2.31）。 */
    public boolean isSupported() {
        return compareTo(MINIMUM) >= 0;
    }

    @Override
    public int compareTo(GitVersion other) {
        int result = Integer.compare(major, other.major);
        if (result != 0) {
            return result;
        }
        result = Integer.compare(minor, other.minor);
        return result != 0 ? result : Integer.compare(patch, other.patch);
    }

    /** 显示用的版本号，如 {@code 2.45.1}；后续的发行版后缀不显示。 */
    @Override
    public String toString() {
        return major + "." + minor + "." + patch;
    }
}

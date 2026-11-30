package edu.pbl.gitviz.persistence;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.google.gson.stream.JsonWriter;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 所有 JSON 文件的读写入口（§3.5）。
 *
 * <p>Gson 配置：开启格式化输出（便于阅读）、输出 null（让字段齐全，方便查看）、关闭 HTML 转义
 * （避免 Git 相关文字里的 {@code <}、{@code =} 变成 {@code \u003c} 这类形式），并为
 * {@link OffsetDateTime} 与 {@link LocalDate} 注册 ISO-8601 适配器。
 *
 * <p>文件一律 UTF-8、不带 BOM。时间按 §3.4.1 的约定保存为 ISO-8601（如 {@code 2026-11-01T21:52:18+08:00}），
 * 日期保存为 {@code yyyy-MM-dd}。
 */
public final class GitVizJson {

    /** 当前的文件格式版本（§3.4.1）。升级规则见 §3.5，由 #5 实现。 */
    public static final int SCHEMA_VERSION = 1;

    private static final char BOM = '\uFEFF';

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .serializeNulls()
            .disableHtmlEscaping()
            .registerTypeAdapter(OffsetDateTime.class, new OffsetDateTimeAdapter())
            .registerTypeAdapter(LocalDate.class, new LocalDateAdapter())
            .create();

    private GitVizJson() {
    }

    public static Gson gson() {
        return GSON;
    }

    public static String toJson(Object value) {
        return GSON.toJson(value);
    }

    public static <T> T fromJson(String json, Type type) {
        T value = GSON.fromJson(json, type);
        if (value == null) {
            throw new IllegalStateException("JSON 内容为空");
        }
        return value;
    }

    /**
     * 读取整个文件。UTF-8 解码，并跳过可能存在的 BOM——JSON 文件本身不写 BOM，
     * 但用户用记事本另存后可能带上。
     */
    public static String readString(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        return !text.isEmpty() && text.charAt(0) == BOM ? text.substring(1) : text;
    }

    /** 带时区的时间按 ISO-8601 保存，例如 {@code 2026-11-01T21:52:18+08:00}。 */
    private static final class OffsetDateTimeAdapter extends TypeAdapter<OffsetDateTime> {

        @Override
        public void write(JsonWriter out, OffsetDateTime value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.toString());
            }
        }

        @Override
        public OffsetDateTime read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return OffsetDateTime.parse(in.nextString());
        }
    }

    /** 日期按 {@code yyyy-MM-dd} 保存。 */
    private static final class LocalDateAdapter extends TypeAdapter<LocalDate> {

        @Override
        public void write(JsonWriter out, LocalDate value) throws IOException {
            if (value == null) {
                out.nullValue();
            } else {
                out.value(value.toString());
            }
        }

        @Override
        public LocalDate read(JsonReader in) throws IOException {
            if (in.peek() == JsonToken.NULL) {
                in.nextNull();
                return null;
            }
            return LocalDate.parse(in.nextString());
        }
    }
}

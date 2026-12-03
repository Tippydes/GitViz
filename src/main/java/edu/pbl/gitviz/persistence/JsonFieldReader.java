package edu.pbl.gitviz.persistence;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 严格的 JSON 树解析与字段校验工具（§3.4.1、§3.4.2–§3.4.5）。
 *
 * <p>与 Gson 直接映射 POJO 不同，这里在校验每个字段前先检查 JSON 原始类型，防止 {@code "14"}
 * 被静默强转成整数或单条坏记录把整份列表拖垮；同时为设置类文件提供按字段回退默认值的辅助方法。
 */
public final class JsonFieldReader {

    private JsonFieldReader() {
    }

    /** 严格解析顶层 JSON 对象；空内容、尾随垃圾文本或非对象（如数组/标量）均视为损坏。 */
    public static JsonObject parseStrictObject(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("JSON 内容为空");
        }
        try (JsonReader reader = new JsonReader(new StringReader(raw))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement root = JsonParser.parseReader(reader);
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw new IllegalStateException("JSON 末尾存在多余内容");
            }
            if (!root.isJsonObject()) {
                throw new IllegalStateException("JSON 顶层必须是对象");
            }
            return root.getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException("读取 JSON 文本失败", e);
        }
    }

    /** 读取严格整数（必须是 JSON 数字且无小数部分）；不满足时返回空。 */
    public static OptionalInt readStrictInt(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return OptionalInt.empty();
        }
        JsonPrimitive primitive = el.getAsJsonPrimitive();
        if (!primitive.isNumber()) {
            return OptionalInt.empty();
        }
        try {
            return OptionalInt.of(new BigDecimal(primitive.getAsString()).intValueExact());
        } catch (ArithmeticException | NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    /** 读取严格有限浮点数（必须是 JSON 数字且非 NaN/Infinity）；不满足时返回空。 */
    public static OptionalDouble readStrictDouble(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive()) {
            return OptionalDouble.empty();
        }
        JsonPrimitive primitive = el.getAsJsonPrimitive();
        if (!primitive.isNumber()) {
            return OptionalDouble.empty();
        }
        try {
            double value = Double.parseDouble(primitive.getAsString());
            return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
        } catch (NumberFormatException e) {
            return OptionalDouble.empty();
        }
    }

    public static int requireInt(JsonObject obj, String key, int min, int max) {
        OptionalInt parsed = readStrictInt(obj, key);
        if (parsed.isEmpty()) {
            throw new IllegalArgumentException(key + " 必须是整数");
        }
        int value = parsed.getAsInt();
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " 超出允许范围 [" + min + ", " + max + "]：" + value);
        }
        return value;
    }

    public static boolean requireBoolean(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            throw new IllegalArgumentException(key + " 必须是布尔值");
        }
        return el.getAsBoolean();
    }

    public static String requireString(JsonObject obj, String key, int minLen, int maxLen) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串");
        }
        String value = el.getAsString();
        if (value.length() < minLen || value.length() > maxLen) {
            throw new IllegalArgumentException(key + " 长度必须在 " + minLen + "～" + maxLen + " 之间");
        }
        return value;
    }

    public static String optionalString(JsonObject obj, String key, int maxLen) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串或 null");
        }
        String value = el.getAsString();
        if (value.length() > maxLen) {
            throw new IllegalArgumentException(key + " 长度不能超过 " + maxLen);
        }
        return value;
    }

    public static String requireUuid(JsonObject obj, String key) {
        String raw = requireString(obj, key, 36, 36);
        if (!isCanonicalLowerUuid(raw)) {
            throw new IllegalArgumentException(key + " 不是有效的 36 位小写 UUID：" + raw);
        }
        return raw;
    }

    /** 可选 UUID；若存在但为非字符串则抛错，若为非法 UUID 字符串则修复为 null（§3.3.3 第 3 步）。 */
    public static String optionalUuidWithRepair(JsonObject obj, String key, Consumer<String> onRepair) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串或 null");
        }
        String raw = el.getAsString();
        if (!isCanonicalLowerUuid(raw)) {
            onRepair.accept("非法 UUID 已修复为 null：" + raw);
            return null;
        }
        return raw;
    }

    public static OffsetDateTime requireOffsetDateTime(JsonObject obj, String key) {
        String raw = requireString(obj, key, 1, 64);
        return parseOffsetDateTime(key, raw);
    }

    /** 可选 ISO-8601 时间；键缺失或值为 null 时返回 null。 */
    public static OffsetDateTime optionalOffsetDateTime(JsonObject obj, String key) {
        String raw = optionalString(obj, key, 64);
        return raw == null ? null : parseOffsetDateTime(key, raw);
    }

    /** 可选 ISO-8601 日期（{@code yyyy-MM-dd}）；键缺失或值为 null 时返回 null。 */
    public static LocalDate optionalLocalDate(JsonObject obj, String key) {
        String raw = optionalString(obj, key, 32);
        if (raw == null) {
            return null;
        }
        try {
            return LocalDate.parse(raw);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(key + " 不是有效的 yyyy-MM-dd 日期：" + raw, e);
        }
    }

    private static OffsetDateTime parseOffsetDateTime(String key, String raw) {
        try {
            return OffsetDateTime.parse(raw);
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException(key + " 不是有效的 ISO-8601 时间：" + raw, e);
        }
    }

    /**
     * 读取枚举值：缺失或非字符串抛出类型错误；若为字符串但取值为未知枚举常量，回退到默认值（§3.4.1）。
     */
    public static <E extends Enum<E>> E requireEnumWithFallback(JsonObject obj, String key, Class<E> enumType,
                                                                E fallback, Consumer<String> onFallback) {
        Objects.requireNonNull(enumType, "enumType");
        Objects.requireNonNull(fallback, "fallback");
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            throw new IllegalArgumentException(key + " 不能为空");
        }
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            throw new IllegalArgumentException(key + " 必须是字符串枚举值");
        }
        return parseEnumOrFallback(el.getAsString(), enumType, fallback, onFallback);
    }

    /** 设置类文件专用：缺失、类型错误或未知枚举均回退默认值，并回调通知修复计数。 */
    public static <E extends Enum<E>> E enumWithFallback(JsonObject obj, String key, Class<E> enumType,
                                                         E fallback, Consumer<String> onRepair) {
        Objects.requireNonNull(enumType, "enumType");
        Objects.requireNonNull(fallback, "fallback");
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            onRepair.accept("缺失或非字符串，回退为 " + fallback.name());
            return fallback;
        }
        return parseEnumOrFallback(el.getAsString(), enumType, fallback, onRepair);
    }

    private static <E extends Enum<E>> E parseEnumOrFallback(String raw, Class<E> enumType, E fallback,
                                                             Consumer<String> onFallback) {
        try {
            return Enum.valueOf(enumType, raw);
        } catch (IllegalArgumentException e) {
            onFallback.accept("未知取值 " + raw + "，回退为 " + fallback.name());
            return fallback;
        }
    }

    /** 设置类文件专用：非整数或越界时回退默认值。 */
    public static int intInRangeWithFallback(JsonObject obj, String key, int min, int max,
                                             int fallback, Consumer<String> onRepair) {
        OptionalInt parsed = readStrictInt(obj, key);
        if (parsed.isEmpty()) {
            onRepair.accept("缺失或非整数，回退为 " + fallback);
            return fallback;
        }
        int value = parsed.getAsInt();
        if (value < min || value > max) {
            onRepair.accept("超出范围 [" + min + ", " + max + "]（实际 " + value + "），回退为 " + fallback);
            return fallback;
        }
        return value;
    }

    /** 设置类文件专用：非有限浮点数或越界时回退默认值（§3.4.2 表 10 比例字段）。 */
    public static double doubleInRangeWithFallback(JsonObject obj, String key, double min, double max,
                                                   double fallback, Consumer<String> onRepair) {
        OptionalDouble parsed = readStrictDouble(obj, key);
        if (parsed.isEmpty()) {
            onRepair.accept("缺失或非有效数字，回退为 " + fallback);
            return fallback;
        }
        double value = parsed.getAsDouble();
        if (value < min || value > max) {
            onRepair.accept("超出范围 [" + min + ", " + max + "]（实际 " + value + "），回退为 " + fallback);
            return fallback;
        }
        return value;
    }

    /** 设置类文件专用：可选浮点数；缺失或 null 原样返回 null，非有效数字回退为 null（§3.4.2 表 10 坐标）。 */
    public static Double optionalDoubleWithFallback(JsonObject obj, String key, Consumer<String> onRepair) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        OptionalDouble parsed = readStrictDouble(obj, key);
        if (parsed.isEmpty()) {
            onRepair.accept("非有效数字，回退为 null");
            return null;
        }
        return parsed.getAsDouble();
    }

    /** 设置类文件专用：非字符串或长度不合法时回退默认值。 */
    public static String stringWithFallback(JsonObject obj, String key, int minLen, int maxLen,
                                            String fallback, Consumer<String> onRepair) {
        JsonElement el = obj.get(key);
        if (el == null) {
            onRepair.accept("缺失或非字符串，回退默认值");
            return fallback;
        }
        return validateString(el, minLen, maxLen, fallback, "缺失或非字符串，回退默认值", onRepair);
    }

    /** 设置类文件专用：可选字符串；缺失或 null 原样返回 null，非字符串或长度超界时回退默认值（§3.4.2 表 9）。 */
    public static String optionalStringWithFallback(JsonObject obj, String key, int minLen, int maxLen,
                                                    String fallback, Consumer<String> onRepair) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull()) {
            return null;
        }
        return validateString(el, minLen, maxLen, fallback, "非字符串，回退默认值", onRepair);
    }

    private static String validateString(JsonElement el, int minLen, int maxLen, String fallback,
                                         String wrongTypeReason, Consumer<String> onRepair) {
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) {
            onRepair.accept(wrongTypeReason);
            return fallback;
        }
        String value = el.getAsString();
        if (value.length() < minLen || value.length() > maxLen) {
            onRepair.accept("长度超出范围 [" + minLen + ", " + maxLen + "]，回退默认值");
            return fallback;
        }
        return value;
    }

    /** 设置类文件专用：缺失或非布尔值时回退默认值。 */
    public static boolean booleanWithFallback(JsonObject obj, String key, boolean fallback,
                                              Consumer<String> onRepair) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            onRepair.accept("缺失或非布尔值，回退为 " + fallback);
            return fallback;
        }
        return el.getAsBoolean();
    }

    /** 是否为规范的 36 位小写 UUID（{@link #requireUuid} 与缓存元信息共用）。 */
    static boolean isCanonicalLowerUuid(String value) {
        if (value.length() != 36) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equals(value);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}

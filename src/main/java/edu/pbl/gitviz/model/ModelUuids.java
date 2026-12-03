package edu.pbl.gitviz.model;

import java.util.Objects;
import java.util.UUID;

/**
 * 模型层共用的 36 位小写带连字符 UUID 校验（§3.4.1）。
 */
final class ModelUuids {

    private ModelUuids() {
    }

    static String requireUuid(String value, String field) {
        Objects.requireNonNull(value, field);
        UUID parsed;
        try {
            parsed = UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(field + " 不是有效的 UUID：" + value, e);
        }
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException(field + " 必须是小写、带连字符的 36 位形式：" + value);
        }
        return value;
    }
}

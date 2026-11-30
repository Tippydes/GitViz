package edu.pbl.gitviz.persistence;

import com.google.gson.JsonObject;

/**
 * 单步 JSON 格式迁移（§3.5）：把 {@code v} 版本的 JSON 对象转换为 {@code v + 1} 版本。
 */
@FunctionalInterface
public interface SchemaMigration {

    JsonObject migrate(JsonObject document);
}

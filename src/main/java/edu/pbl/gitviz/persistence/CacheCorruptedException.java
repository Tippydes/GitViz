package edu.pbl.gitviz.persistence;

/**
 * 缓存的内容不可信：文件缺失、格式不认识、行数与 meta.json 不符、存在找不到所属提交的孤儿行等。
 *
 * <p>这不是错误，只是一个判定结果：缓存随时可以从 Git 重建，所以调用方丢弃它、转全量构建即可
 * （§3.7 表 18"CSV 行数不符或存在孤儿行"）。之所以用异常而不是返回值，是因为触发点分散在
 * 逐行读取的过程中，逐层判断会更啰嗦。
 */
public final class CacheCorruptedException extends Exception {

    private static final long serialVersionUID = 1L;

    public CacheCorruptedException(String message) {
        super(message);
    }

    public CacheCorruptedException(String message, Throwable cause) {
        super(message, cause);
    }
}

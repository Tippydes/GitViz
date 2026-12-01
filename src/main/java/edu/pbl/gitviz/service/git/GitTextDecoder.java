package edu.pbl.gitviz.service.git;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * 把 {@code git show} 的原始字节解码成文本，并判断它是否真的是合法的 UTF-8（§2.2.4 ④）。
 *
 * <p>不能直接用 {@code new String(bytes, UTF_8)} 判断编码：它把非法字节静默换成 U+FFFD，
 * 于是"文件是 GBK 编码"和"文件里本来就有 U+FFFD"看起来完全一样。这里先用严格模式试解码，
 * 失败才退回宽松解码；宽松的结果只用于显示，{@code nonUtf8} 标记则来自严格模式的结论。
 */
final class GitTextDecoder {

    /**
     * @param text    解码后的文本；{@code nonUtf8} 为 true 时其中的坏字节已变成 U+FFFD
     * @param nonUtf8 原始字节中存在无法按 UTF-8 解码的序列
     */
    record Decoded(String text, boolean nonUtf8) {
    }

    private GitTextDecoder() {
    }

    static Decoded decodeUtf8(byte[] bytes) {
        CharsetDecoder strict = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return new Decoded(strict.decode(ByteBuffer.wrap(bytes)).toString(), false);
        } catch (CharacterCodingException notUtf8) {
            return new Decoded(new String(bytes, StandardCharsets.UTF_8), true);
        }
    }
}

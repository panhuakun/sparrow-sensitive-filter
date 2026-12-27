package com.sparrow.sensitivefilter.core.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 分块器契约：覆盖全文、只在行首切、单行不切、私钥块不切、带上下文重叠。
 */
class TextChunkerTest {

    @Test
    @DisplayName("不超过分块大小：单块覆盖全文")
    void smallTextIsSingleChunk() {
        assertThat(TextChunker.split("password=1", 64))
                .containsExactly(new TextChunker.Chunk(0, 10, 0, 10));
    }

    @Test
    @DisplayName("core 区间首尾相接覆盖全文，scan 区间向两侧扩展上下文行")
    void coresCoverWholeTextAndScansOverlap() {
        String content = "aaa\nbbb\nccc\nddd";

        List<TextChunker.Chunk> chunks = TextChunker.split(content, 10);

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).coreStart()).isZero();
        assertThat(chunks.get(chunks.size() - 1).coreEnd()).isEqualTo(content.length());
        for (int i = 1; i < chunks.size(); i++) {
            assertThat(chunks.get(i).coreStart()).isEqualTo(chunks.get(i - 1).coreEnd());
        }
        // 后一块的扫描窗口必须回看到前一块的若干行，否则跨块的"键在前、值在后"会漏判
        assertThat(chunks.get(1).scanStart()).isLessThan(chunks.get(1).coreStart());
    }

    @Test
    @DisplayName("单行超过分块大小：整行一块，不从行中间切")
    void oversizedLineIsNeverSplit() {
        String content = "x".repeat(100);

        assertThat(TextChunker.split(content, 10))
                .containsExactly(new TextChunker.Chunk(0, 100, 0, 100));
    }

    @Test
    @DisplayName("PEM 私钥块跨行时块边界不得落在私钥块内部")
    void pemBlockIsNeverSplit() {
        String pem = "-----BEGIN RSA PRIVATE KEY-----\n"
                + "MIIEowIBAAKCAQEA\n"
                + "AAAABBBBCCCCDDDD\n"
                + "-----END RSA PRIVATE KEY-----";
        String content = "line1\nline2\nline3\n" + pem + "\nline4";

        List<TextChunker.Chunk> chunks = TextChunker.split(content, 20);

        int blockStart = content.indexOf("-----BEGIN");
        int blockEnd = content.indexOf("-----END") + "-----END RSA PRIVATE KEY-----".length();
        for (TextChunker.Chunk chunk : chunks) {
            assertThat(chunk.coreEnd() > blockStart && chunk.coreEnd() < blockEnd)
                    .as("块边界 %d 落在私钥块 (%d, %d) 内", chunk.coreEnd(), blockStart, blockEnd)
                    .isFalse();
        }
        // 含私钥块的窗口必须扩展到整块，否则两半都不含 END
        assertThat(chunks).anySatisfy(chunk -> {
            assertThat(chunk.scanStart()).isLessThanOrEqualTo(blockStart);
            assertThat(chunk.scanEnd()).isGreaterThanOrEqualTo(blockEnd);
        });
    }
}

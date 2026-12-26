package io.github.beddeak.invecat;

import java.nio.ByteBuffer;
import java.util.Base64;

/** Validate the Paper 26.3 item-array frame before the server allocates its arrays. */
final class ItemFrame {
    private ItemFrame() { }

    static byte[] decode(String text, int... allowedCounts) {
        if (text == null) { throw new IllegalArgumentException("아이템 데이터 누락"); }
        byte[] bytes = Base64.getDecoder().decode(text);
        ByteBuffer input = ByteBuffer.wrap(bytes);
        if (input.remaining() < 5 || input.get() != 1) { throw invalid(); }
        int count = input.getInt();
        boolean allowed = false;
        for (int expected : allowedCounts) {
            if (count == expected && expected >= 0) { allowed = true; }
        }
        if (!allowed) { throw invalid(); }
        for (int i = 0; i < count; i++) {
            if (input.remaining() < Integer.BYTES) { throw invalid(); }
            int length = input.getInt();
            if (length < 0 || length > input.remaining()) { throw invalid(); }
            input.position(input.position() + length);
        }
        if (input.hasRemaining()) { throw invalid(); }
        return bytes;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("아이템 데이터의 버전, 크기 또는 칸 수 오류");
    }
}

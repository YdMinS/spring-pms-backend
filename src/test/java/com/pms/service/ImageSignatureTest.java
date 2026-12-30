package com.pms.service;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_19 / D19: the format comes from the bytes. */
class ImageSignatureTest {

    @Test
    void detect_readsTheFourImageFormats() {
        assertThat(ImageSignature.detect(hex("FFD8FF00"))).contains(new ImageSignature("image/jpeg", "jpg"));
        assertThat(ImageSignature.detect(hex("89504E4701"))).contains(new ImageSignature("image/png", "png"));
        assertThat(ImageSignature.detect(hex("47494638"))).contains(new ImageSignature("image/gif", "gif"));
        assertThat(ImageSignature.detect(hex("524946460000000057454250")))
                .contains(new ImageSignature("image/webp", "webp"));
        assertThat(ImageSignature.detect("%PDF-1.4".getBytes(StandardCharsets.US_ASCII))).isEmpty();
        assertThat(ImageSignature.detect(new byte[0])).isEmpty();
    }

    private static byte[] hex(String value) {
        return HexFormat.of().parseHex(value);
    }
}

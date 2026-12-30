package com.pms.service;

import java.util.Optional;

/**
 * Image format read from the first bytes — a remote server's {@code Content-Type} is not trusted. The single check for
 * JPEG · PNG · GIF · WEBP, shared by {@link MarketImageStoreImpl} and the LotteON inquiry attachments
 * (FEATURE_2612_19 / D19).
 *
 * <pre>
 * ImageSignature.detect(bytes).map(ImageSignature::contentType).orElse("application/octet-stream");
 * </pre>
 *
 * <p>⚠️ Only the signature is read; the rest of the file may still be broken. ❌ Not for product photo uploads, which
 * accept JPEG and PNG only ({@code ProductImageServiceImpl}).
 *
 * @param contentType e.g. {@code image/jpeg}
 * @param extension   file extension without the dot, e.g. {@code jpg}
 */
public record ImageSignature(String contentType, String extension) {

    /** @return the format, or empty when the bytes are none of the four */
    public static Optional<ImageSignature> detect(byte[] content) {
        byte[] b = content;
        if (b.length >= 3 && b[0] == (byte) 0xFF && b[1] == (byte) 0xD8 && b[2] == (byte) 0xFF) {
            return Optional.of(new ImageSignature("image/jpeg", "jpg"));
        }
        if (b.length >= 4 && b[0] == (byte) 0x89 && b[1] == 0x50 && b[2] == 0x4E && b[3] == 0x47) {
            return Optional.of(new ImageSignature("image/png", "png"));
        }
        if (b.length >= 4 && b[0] == 0x47 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x38) {
            return Optional.of(new ImageSignature("image/gif", "gif"));
        }
        if (b.length >= 12 && b[0] == 0x52 && b[1] == 0x49 && b[2] == 0x46 && b[3] == 0x46
                && b[8] == 0x57 && b[9] == 0x45 && b[10] == 0x42 && b[11] == 0x50) {
            return Optional.of(new ImageSignature("image/webp", "webp"));
        }
        return Optional.empty();
    }
}

package com.pms.service;

import com.pms.config.ImageStorageProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** {@link MarketImageStore} implementation — {@link ProductImageLoader} reads, {@link ImageStorageService} stores. */
@Service
@RequiredArgsConstructor
public class MarketImageStoreImpl implements MarketImageStore {

    private static final String STORAGE_CATEGORY = "thumbnails";

    private final ProductImageLoader productImageLoader;
    private final ImageStorageService imageStorageService;
    private final ImageStorageProperties imageStorageProperties;

    @Override
    public String copy(String marketUrl, Long listingId, int index) {
        String target = marketUrl == null ? "" : marketUrl.trim();
        if (target.startsWith("http://")) {
            target = "https://" + target.substring("http://".length());
        }
        // A non-https value would make the loader read our own storage — never accept it.
        if (!target.startsWith("https://")) {
            throw new IllegalArgumentException("마켓 사진 주소가 올바르지 않습니다: " + marketUrl);
        }
        byte[] bytes = productImageLoader.loadUrl(target);
        if (bytes.length > imageStorageProperties.getMaxFileSize()) {
            throw new IllegalArgumentException("마켓 사진 크기가 허용치를 넘습니다: " + marketUrl);
        }
        // By the first bytes — the market's Content-Type is not trusted.
        ImageSignature signature = ImageSignature.detect(bytes)
                .orElseThrow(() -> new IllegalArgumentException("마켓 사진이 이미지 파일이 아닙니다: " + marketUrl));
        return imageStorageService.uploadBytes(bytes, STORAGE_CATEGORY,
                "listing_" + listingId + "_market_" + System.currentTimeMillis() + "_" + index + "."
                        + signature.extension(),
                signature.contentType());
    }
}

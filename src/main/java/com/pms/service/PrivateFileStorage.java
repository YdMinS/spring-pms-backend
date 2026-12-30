package com.pms.service;

/**
 * Storage for files that must never get a public address (FEATURE_2612_19 / D26) — today the attachments customers put
 * on LotteON seller inquiries.
 *
 * <ul>
 *   <li>Private bucket only ({@code oklyx.private-file.bucket}). It makes no public URL — read the bytes with
 *       {@link #get} and send them from our own server after the login check.</li>
 *   <li>On local and test there is no S3 client, so {@link #isReady()} is always false.</li>
 * </ul>
 *
 * <pre>
 * if (privateFileStorage.isReady()) {
 *     privateFileStorage.put("tenants/3/inquiry-attachments/77/1", bytes, "image/png");
 * }
 * byte[] copy = privateFileStorage.get("tenants/3/inquiry-attachments/77/1");
 * </pre>
 *
 * <p>⚠️ Check {@link #isReady()} first: {@link #put} and {@link #get} throw {@link IllegalStateException} otherwise.
 * <p>❌ Do not mix it with {@link ImageStorageService} — that one is the public product photo bucket.
 */
public interface PrivateFileStorage {

    /** True when a bucket name is set and an S3 client exists. */
    boolean isReady();

    /** Stores the bytes under the key as given; an existing object is overwritten. */
    void put(String key, byte[] content, String contentType);

    /** @throws com.pms.exception.PrivateFileNotFoundException when the bucket has no such object */
    byte[] get(String key);
}

package com.pms.service;

import com.pms.config.PrivateFileProperties;
import com.pms.exception.PrivateFileNotFoundException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_19 / D26 · D30: the private bucket only, no ACL, a deleted object is told apart. No real S3 access. */
@ExtendWith(MockitoExtension.class)
class S3PrivateFileStorageTest {

    private static final byte[] PNG = {(byte) 0x89, 0x50, 0x4E, 0x47, 0x01};

    @Mock private S3Client s3Client;

    @Test
    void isReady_needsABucketAndAClient() {
        assertThat(storage("", s3Client).isReady()).isFalse();
        assertThat(storage("private-test", null).isReady()).isFalse();
        assertThat(storage("private-test", s3Client).isReady()).isTrue();
    }

    @Test
    void put_usesThePrivateBucket_withoutAcl() {
        storage("private-test", s3Client).put("tenants/3/inquiry-attachments/77/1", PNG, "image/png");

        ArgumentCaptor<PutObjectRequest> request = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3Client).putObject(request.capture(), any(RequestBody.class));
        assertThat(request.getValue().bucket()).isEqualTo("private-test");
        assertThat(request.getValue().key()).isEqualTo("tenants/3/inquiry-attachments/77/1");
        assertThat(request.getValue().contentType()).isEqualTo("image/png");
        assertThat(request.getValue().acl()).isNull();
    }

    @Test
    void get_missingObject_isNotFound_otherErrorsPass() {
        S3Exception denied = (S3Exception) S3Exception.builder().message("denied").statusCode(403).build();
        given(s3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .willThrow(NoSuchKeyException.builder().message("none").build())
                .willThrow(denied);
        S3PrivateFileStorage storage = storage("private-test", s3Client);

        assertThatThrownBy(() -> storage.get("k")).isInstanceOf(PrivateFileNotFoundException.class);
        assertThatThrownBy(() -> storage.get("k")).isSameAs(denied);
    }

    private static S3PrivateFileStorage storage(String bucket, S3Client client) {
        PrivateFileProperties properties = new PrivateFileProperties();
        properties.setBucket(bucket);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        if (client != null) {
            beans.addBean("s3Client", client);
        }
        return new S3PrivateFileStorage(beans.getBeanProvider(S3Client.class), properties);
    }
}

package com.pms.service.inquiry;

import com.pms.domain.CustomerInquiry;
import com.pms.domain.InquiryType;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.repository.CustomerInquiryRepository;
import com.pms.repository.LotteonInquiryAttachmentRepository;
import com.pms.service.inquiry.LotteonInquiryAttachmentRecorder.AttachmentRow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

/** FEATURE_2612_19 / D23 · D30: what a re-sync and a fetch result may change on an attachment row. */
@ExtendWith(MockitoExtension.class)
class LotteonInquiryAttachmentRecorderTest {

    @Mock private LotteonInquiryAttachmentRepository lotteonInquiryAttachmentRepository;
    @Mock private CustomerInquiryRepository customerInquiryRepository;
    @InjectMocks private LotteonInquiryAttachmentRecorder recorder;

    @Test
    void register_addsNewFilesAfterTheLastSeq() {
        inquiryWith(row(1, "F1", "A", LotteonInquiryAttachmentStatus.STORED).storedKey("k").build());

        recorder.register(9L, "779", List.of(new AttachmentRow("F1", "B", null), new AttachmentRow("F2", "B", "png"),
                new AttachmentRow("F2", "B", "png")));

        LotteonInquiryAttachment saved = saved(1).get(0);
        assertThat(saved.getCustomerInquiry().getId()).isEqualTo(77L);
        assertThat(saved.getFileId()).isEqualTo("F2");
        assertThat(saved.getOpenApiUrl()).isEqualTo("B");
        assertThat(saved.getFileExt()).isEqualTo("png");
        assertThat(saved.getSeq()).isEqualTo(2);
        assertThat(saved.getStatus()).isEqualTo(LotteonInquiryAttachmentStatus.PENDING);
        assertThat(saved.getStoredKey()).isNull();
    }

    @Test
    void register_movesTheAddressOnlyWithoutACopy() {
        inquiryWith(row(1, "F1", "A", LotteonInquiryAttachmentStatus.FAILED).failureReason("x").build(),
                row(2, "F2", "A", LotteonInquiryAttachmentStatus.TOO_LARGE).build(),
                row(3, "F3", "B", LotteonInquiryAttachmentStatus.PENDING).build());

        recorder.register(9L, "779", List.of(new AttachmentRow("F1", "B", null), new AttachmentRow("F2", "B", null),
                new AttachmentRow("F3", "B", null)));

        assertThat(saved(2)).extracting(LotteonInquiryAttachment::getFileId, LotteonInquiryAttachment::getStatus,
                        LotteonInquiryAttachment::getOpenApiUrl, LotteonInquiryAttachment::getFailureReason)
                .containsExactly(tuple("F1", LotteonInquiryAttachmentStatus.FAILED, "B", "x"),
                        tuple("F2", LotteonInquiryAttachmentStatus.TOO_LARGE, "B", null));
    }

    @Test
    void register_unknownInquiry_savesNothing() {
        given(customerInquiryRepository.findByMarketplaceAccount_IdAndInquiryTypeAndExternalInquiryId(9L,
                InquiryType.SELLER_INQUIRY, "779")).willReturn(Optional.empty());

        recorder.register(9L, "779", List.of(new AttachmentRow("F1", "B", null)));

        verify(lotteonInquiryAttachmentRepository, never()).save(any());
    }

    @Test
    void recordFetchFailure_neverOverwritesACopy() {
        given(lotteonInquiryAttachmentRepository.findById(1L)).willReturn(Optional.of(
                row(1, "F1", "A", LotteonInquiryAttachmentStatus.STORED).storedKey("k").build()));
        given(lotteonInquiryAttachmentRepository.findById(2L)).willReturn(Optional.of(
                row(2, "F2", "A", LotteonInquiryAttachmentStatus.PENDING).build()));

        recorder.recordFetchFailure(1L, LotteonInquiryAttachmentStatus.FAILED, "x".repeat(501));
        recorder.recordFetchFailure(2L, LotteonInquiryAttachmentStatus.FAILED, "x".repeat(501));

        LotteonInquiryAttachment saved = saved(1).get(0);
        assertThat(saved.getId()).isEqualTo(2L);
        assertThat(saved.getStatus()).isEqualTo(LotteonInquiryAttachmentStatus.FAILED);
        assertThat(saved.getFailureReason()).hasSize(500);
    }

    @Test
    void recordFetched_clearsTheFailure() {
        given(lotteonInquiryAttachmentRepository.findById(1L)).willReturn(Optional.of(
                row(1, "F1", "A", LotteonInquiryAttachmentStatus.FAILED).failureReason("x").build()));

        recorder.recordFetched(1L, "k", "image/png");

        LotteonInquiryAttachment saved = saved(1).get(0);
        assertThat(saved.getStatus()).isEqualTo(LotteonInquiryAttachmentStatus.STORED);
        assertThat(saved.getStoredKey()).isEqualTo("k");
        assertThat(saved.getContentType()).isEqualTo("image/png");
        assertThat(saved.getStoredAt()).isNotNull();
        assertThat(saved.getFailureReason()).isNull();
    }

    private void inquiryWith(LotteonInquiryAttachment... rows) {
        given(customerInquiryRepository.findByMarketplaceAccount_IdAndInquiryTypeAndExternalInquiryId(9L,
                InquiryType.SELLER_INQUIRY, "779"))
                .willReturn(Optional.of(CustomerInquiry.builder().id(77L).build()));
        given(lotteonInquiryAttachmentRepository.findByCustomerInquiry_IdOrderBySeqAsc(77L)).willReturn(List.of(rows));
    }

    private static LotteonInquiryAttachment.LotteonInquiryAttachmentBuilder row(int seq, String fileId, String url,
                                                                               LotteonInquiryAttachmentStatus status) {
        return LotteonInquiryAttachment.builder().id((long) seq).seq(seq).fileId(fileId).openApiUrl(url)
                .status(status);
    }

    private List<LotteonInquiryAttachment> saved(int count) {
        ArgumentCaptor<LotteonInquiryAttachment> captor = ArgumentCaptor.forClass(LotteonInquiryAttachment.class);
        verify(lotteonInquiryAttachmentRepository, times(count)).save(captor.capture());
        return captor.getAllValues();
    }
}

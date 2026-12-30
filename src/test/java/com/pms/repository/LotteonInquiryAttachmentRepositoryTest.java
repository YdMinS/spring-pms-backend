package com.pms.repository;

import com.pms.common.TestJpaConfig;
import com.pms.domain.CustomerInquiry;
import com.pms.domain.InquiryStatus;
import com.pms.domain.InquiryType;
import com.pms.domain.LotteonInquiryAttachment;
import com.pms.domain.LotteonInquiryAttachmentStatus;
import com.pms.domain.MarketplaceAccount;
import com.pms.domain.Platform;
import com.pms.domain.Seller;
import com.pms.fixture.MarketplaceAccountFixture;
import com.pms.security.crypto.AesAttributeConverter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_19 / R6: which attachments a round fetches, and in which order. */
@DataJpaTest
@ActiveProfiles("test")
@Import({TestJpaConfig.class, AesAttributeConverter.class})
class LotteonInquiryAttachmentRepositoryTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 12, 25, 0, 0);

    @Autowired private LotteonInquiryAttachmentRepository lotteonInquiryAttachmentRepository;
    @Autowired private TestEntityManager em;

    @Test
    void findFetchable_filtersAndPutsPendingFirst() {
        MarketplaceAccount accountA = persistAccount("셀러A", "111-11-11111");
        MarketplaceAccount accountB = persistAccount("셀러B", "222-22-22222");
        CustomerInquiry inquiry = persistInquiry(accountA, "I-1", FROM);
        LotteonInquiryAttachment failed = persistAttachment(inquiry, 1, LotteonInquiryAttachmentStatus.FAILED);
        persistAttachment(inquiry, 2, LotteonInquiryAttachmentStatus.STORED);
        persistAttachment(inquiry, 3, LotteonInquiryAttachmentStatus.TOO_LARGE);
        LotteonInquiryAttachment pending = persistAttachment(inquiry, 4, LotteonInquiryAttachmentStatus.PENDING);
        persistAttachment(persistInquiry(accountA, "I-2", FROM.minusSeconds(1)), 1,
                LotteonInquiryAttachmentStatus.PENDING);
        persistAttachment(persistInquiry(accountB, "I-3", FROM), 1, LotteonInquiryAttachmentStatus.PENDING);
        em.flush();
        em.clear();

        assertThat(lotteonInquiryAttachmentRepository.findFetchable(accountA.getId(), FROM, PageRequest.of(0, 20)))
                .extracting(LotteonInquiryAttachment::getId).containsExactly(pending.getId(), failed.getId());
        assertThat(lotteonInquiryAttachmentRepository.findFetchable(accountA.getId(), FROM, PageRequest.of(0, 1)))
                .extracting(LotteonInquiryAttachment::getId).containsExactly(pending.getId());
    }

    private MarketplaceAccount persistAccount(String sellerName, String bizReg) {
        Seller seller = Seller.builder().sellerName(sellerName).businessRegistration(bizReg).build();
        em.persist(seller);
        MarketplaceAccount account = MarketplaceAccountFixture.coupangCoreBuilder()
                .seller(seller).platform(Platform.LOTTEON)
                .isActive(true).build();
        em.persist(account);
        return account;
    }

    private CustomerInquiry persistInquiry(MarketplaceAccount account, String externalId, LocalDateTime inquiredAt) {
        return em.persist(CustomerInquiry.builder()
                .marketplaceAccount(account)
                .platform(Platform.LOTTEON)
                .inquiryType(InquiryType.SELLER_INQUIRY)
                .externalInquiryId(externalId)
                .status(InquiryStatus.UNANSWERED)
                .platformStatus("REQ")
                .inquiredAt(inquiredAt)
                .lastSyncedAt(inquiredAt)
                .build());
    }

    private LotteonInquiryAttachment persistAttachment(CustomerInquiry inquiry, int seq,
                                                       LotteonInquiryAttachmentStatus status) {
        return em.persist(LotteonInquiryAttachment.builder()
                .customerInquiry(inquiry)
                .fileId("F" + seq)
                .openApiUrl("https://openapi.lotteon.com/f/" + seq)
                .seq(seq)
                .status(status)
                .build());
    }
}

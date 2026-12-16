package com.pms.service;

import com.pms.domain.Seller;
import com.pms.domain.SellerShippingPayer;
import com.pms.dto.request.ShippingPayerRequest;
import com.pms.exception.ResourceNotFoundException;
import com.pms.repository.SellerRepository;
import com.pms.repository.SellerShippingPayerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/** The 「배송비 대납」 history save/delete rules (FEATURE_2612_10 R13 · R18 · D37). */
@ExtendWith(MockitoExtension.class)
class SellerShippingPayerServiceImplTest {

    @Mock private SellerShippingPayerRepository sellerShippingPayerRepository;
    @Mock private SellerRepository sellerRepository;

    @InjectMocks private SellerShippingPayerServiceImpl service;

    private final Seller hong = Seller.builder().id(1L).sellerName("홍길동").build();
    private final Seller kim = Seller.builder().id(2L).sellerName("김철수").build();
    private final Seller third = Seller.builder().id(3L).sellerName("이영희").build();
    private final Seller seller7 = Seller.builder().id(7L).sellerName("칠번상사").build();
    private final Seller seller8 = Seller.builder().id(8L).sellerName("팔번상사").build();
    private final Seller seller9 = Seller.builder().id(9L).sellerName("구번상사").build();

    @BeforeEach
    void setUp() {
        lenient().when(sellerRepository.findById(1L)).thenReturn(Optional.of(hong));
        lenient().when(sellerRepository.findById(2L)).thenReturn(Optional.of(kim));
        lenient().when(sellerRepository.findById(3L)).thenReturn(Optional.of(third));
    }

    private static SellerShippingPayer row(Long id, Seller seller, LocalDate startMonth, Seller payer) {
        return SellerShippingPayer.builder().id(id).seller(seller).startMonth(startMonth).payerSeller(payer).build();
    }

    @Test
    void testSaveRejectsSelf() {
        given(sellerRepository.findById(7L)).willReturn(Optional.of(seller7));

        assertThatThrownBy(() -> service.save(7L, new ShippingPayerRequest("2026-12", 7L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("자기 자신을 대신 내 주는 판매자로 지정할 수 없습니다");
        verify(sellerShippingPayerRepository, never()).save(any());
    }

    @Test
    void testSaveOverwritesSameMonth() {
        SellerShippingPayer existing = row(30L, seller7, LocalDate.of(2026, 12, 1), seller8);
        given(sellerRepository.findById(7L)).willReturn(Optional.of(seller7));
        given(sellerRepository.findById(9L)).willReturn(Optional.of(seller9));
        given(sellerShippingPayerRepository.findBySeller_IdAndStartMonth(7L, LocalDate.of(2026, 12, 1)))
                .willReturn(Optional.of(existing));
        given(sellerShippingPayerRepository.findAllWithSellers()).willReturn(List.of(existing));

        service.save(7L, new ShippingPayerRequest("2026-12", 9L));

        ArgumentCaptor<SellerShippingPayer> captor = ArgumentCaptor.forClass(SellerShippingPayer.class);
        verify(sellerShippingPayerRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isEqualTo(30L);
        assertThat(captor.getValue().getPayerSeller().getId()).isEqualTo(9L);
    }

    @Test
    void testSaveSelfPaysWithNull() {
        given(sellerRepository.findById(7L)).willReturn(Optional.of(seller7));
        given(sellerShippingPayerRepository.findBySeller_IdAndStartMonth(7L, LocalDate.of(2027, 1, 1)))
                .willReturn(Optional.empty());

        service.save(7L, new ShippingPayerRequest("2027-01", null));

        ArgumentCaptor<SellerShippingPayer> captor = ArgumentCaptor.forClass(SellerShippingPayer.class);
        verify(sellerShippingPayerRepository).save(captor.capture());
        assertThat(captor.getValue().getId()).isNull();
        assertThat(captor.getValue().getStartMonth()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(captor.getValue().getPayerSeller()).isNull();
    }

    /** D37 ①: the picked payer has its own payer in that month. */
    @Test
    void testSaveRejectsPickingSellerWhoHasPayer() {
        given(sellerShippingPayerRepository.findAllWithSellers()).willReturn(List.of(
                row(10L, hong, LocalDate.of(2026, 10, 1), third),
                row(11L, hong, LocalDate.of(2026, 12, 1), null)));

        assertThatThrownBy(() -> service.save(2L, new ShippingPayerRequest("2026-11", 1L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("홍길동은(는) 2026-11에 배송비를 대신 내 주는 판매자가 지정되어 있어 대신 내 주는 판매자로 고를 수 없습니다");
        verify(sellerShippingPayerRepository, never()).save(any());
    }

    /** D37: a month in which the picked payer pays its own is allowed. */
    @Test
    void testSaveAllowsPayerWhoSelfPaysThatMonth() {
        given(sellerShippingPayerRepository.findAllWithSellers()).willReturn(List.of(
                row(10L, hong, LocalDate.of(2026, 10, 1), third),
                row(11L, hong, LocalDate.of(2026, 12, 1), null)));

        service.save(2L, new ShippingPayerRequest("2027-01", 1L));

        ArgumentCaptor<SellerShippingPayer> captor = ArgumentCaptor.forClass(SellerShippingPayer.class);
        verify(sellerShippingPayerRepository).save(captor.capture());
        assertThat(captor.getValue().getSeller().getId()).isEqualTo(2L);
        assertThat(captor.getValue().getStartMonth()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(captor.getValue().getPayerSeller().getId()).isEqualTo(1L);
    }

    /** D37 ②: the seller pays for another seller in a month it would get a payer. */
    @Test
    void testSaveRejectsPayerWhoPaysForOthers() {
        given(sellerShippingPayerRepository.findAllWithSellers()).willReturn(List.of(
                row(20L, kim, LocalDate.of(2027, 1, 1), hong)));

        assertThatThrownBy(() -> service.save(1L, new ShippingPayerRequest("2026-12", 3L)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("홍길동은(는) 2027-01에 김철수의 배송비를 대신 내 주고 있어 대신 내 주는 판매자를 지정할 수 없습니다");
        verify(sellerShippingPayerRepository, never()).save(any());
    }

    /** D37: deleting a self-pay row revives the earlier payer row and overlaps. */
    @Test
    void testDeleteRejectedWhenEarlierRowRevives() {
        SellerShippingPayer selfPay = row(11L, hong, LocalDate.of(2026, 12, 1), null);
        given(sellerShippingPayerRepository.findAllWithSellers()).willReturn(List.of(
                row(10L, hong, LocalDate.of(2026, 10, 1), third),
                selfPay,
                row(20L, kim, LocalDate.of(2027, 1, 1), hong)));
        given(sellerShippingPayerRepository.findById(11L)).willReturn(Optional.of(selfPay));

        assertThatThrownBy(() -> service.delete(1L, 11L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("홍길동은(는) 2027-01에 김철수의 배송비를 대신 내 주고 있어 대신 내 주는 판매자를 지정할 수 없습니다");
        verify(sellerShippingPayerRepository, never()).delete(any());
    }

    @Test
    void testDeleteOtherSellersRowIsNotFound() {
        given(sellerShippingPayerRepository.findById(5L))
                .willReturn(Optional.of(row(5L, seller8, LocalDate.of(2026, 12, 1), null)));

        assertThatThrownBy(() -> service.delete(7L, 5L)).isInstanceOf(ResourceNotFoundException.class);
        verify(sellerShippingPayerRepository, never()).delete(any());
    }
}

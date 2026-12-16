package com.pms.repository;

import com.pms.domain.SellerShippingPayer;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** The 「배송비 대납」 history (FEATURE_2612_10 D17). */
@Repository
public interface SellerShippingPayerRepository extends JpaRepository<SellerShippingPayer, Long> {

    @EntityGraph(attributePaths = {"seller", "payerSeller"})
    @Query("select p from SellerShippingPayer p")
    List<SellerShippingPayer> findAllWithSellers();

    @EntityGraph(attributePaths = {"payerSeller"})
    @Query("select p from SellerShippingPayer p where p.seller.id = :sellerId order by p.startMonth desc")
    List<SellerShippingPayer> findBySellerIdNewestFirst(@Param("sellerId") Long sellerId);

    Optional<SellerShippingPayer> findBySeller_IdAndStartMonth(Long sellerId, LocalDate startMonth);

    boolean existsBySeller_IdOrPayerSeller_Id(Long sellerId, Long payerSellerId);
}

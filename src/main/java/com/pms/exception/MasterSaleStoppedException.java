package com.pms.exception;

import org.springframework.http.HttpStatus;

/**
 * A sold-out, release or pause action reached a stopped master — nothing was saved or sent
 * (FEATURE_2612_17 / D12 · D20). ListingRegistrationServiceImpl reuses MESSAGE in a 400 (D13).
 */
public class MasterSaleStoppedException extends BusinessException {

    public static final String MESSAGE = "판매 중지된 상품입니다. [판매 재개] 를 먼저 누르세요.";

    public MasterSaleStoppedException() {
        super(MESSAGE, HttpStatus.CONFLICT);
    }
}

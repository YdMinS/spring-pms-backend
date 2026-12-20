package com.pms.exception;

import org.springframework.http.HttpStatus;

/**
 * A sale stop found a master already stopped, or a resume found one that is not — nothing was saved or sent
 * (FEATURE_2612_17 / D16).
 */
public class MasterSaleStatusChangedException extends BusinessException {

    public static final String MESSAGE = "그 사이 판매 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요.";

    public MasterSaleStatusChangedException() {
        super(MESSAGE, HttpStatus.CONFLICT);
    }
}

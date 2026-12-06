package com.pms.exception;

import org.springframework.http.HttpStatus;

/**
 * A release found a master (or channel) no longer sold out inside its transaction — nothing was saved or sent
 * (FEATURE_2612_04 / D20 · D24 · R5). 409 via the generic {@code BusinessException} handler.
 */
public class MasterStockStateChangedException extends BusinessException {

    public static final String MESSAGE = "그 사이 품절 상태가 바뀐 마스터가 있어 아무것도 바꾸지 않았습니다. 새로 불러온 뒤 다시 골라 주세요.";

    public MasterStockStateChangedException() {
        super(MESSAGE, HttpStatus.CONFLICT);
    }
}

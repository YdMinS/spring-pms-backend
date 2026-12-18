package com.pms.config;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.response.PausedOptionView;
import com.pms.service.masterstock.PausedOptionCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** FEATURE_2612_13 / D66 · R7: the collected paused options ride on a success body only. */
class PausedOptionsResponseAdviceTest {

    private final PausedOptionCollector collector = new PausedOptionCollector();
    private final PausedOptionsResponseAdvice advice = new PausedOptionsResponseAdvice(collector);

    private static final PausedOptionView VIEW =
            new PausedOptionView(50L, 7L, "생수", 5L, "판매자1", "COUPANG", "1개", "MASTER_SOLD_OUT");

    @BeforeEach
    void bindRequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    @AfterEach
    void unbindRequest() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    void testAttachesPausedOptionsToSuccess() {
        collector.add(List.of(VIEW));
        ResponseDTO<String> success = ResponseDTO.success("x");

        advice.beforeBodyWrite(success, null, null, null, null, null);

        assertThat(success.getPausedOptions()).containsExactly(VIEW);

        collector.add(List.of(VIEW));
        ResponseDTO<Object> failure = ResponseDTO.failure("x");

        advice.beforeBodyWrite(failure, null, null, null, null, null);

        assertThat(failure.getPausedOptions()).isNull();
    }
}

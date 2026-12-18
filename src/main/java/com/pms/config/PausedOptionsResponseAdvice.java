package com.pms.config;

import com.pms.dto.common.ResponseDTO;
import com.pms.dto.response.PausedOptionView;
import com.pms.service.masterstock.PausedOptionCollector;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.util.List;

/**
 * Puts the paused channel options collected during a human save into the response (FEATURE_2612_13 / D66 · R7).
 *
 * <p>Every endpoint: when the body is a {@link ResponseDTO} with status {@code SUCCESS} and
 * {@link PausedOptionCollector#drain()} is not empty, the list goes into {@code ResponseDTO.pausedOptions}. A failure
 * body never carries it.</p>
 */
@RestControllerAdvice
@RequiredArgsConstructor
public class PausedOptionsResponseAdvice implements ResponseBodyAdvice<Object> {

    private final PausedOptionCollector collector;

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ResponseDTO<?> dto && dto.getStatus() == ResponseDTO.ResponseStatus.SUCCESS) {
            List<PausedOptionView> options = collector.drain();
            if (!options.isEmpty()) {
                dto.attachPausedOptions(options);
            }
        }
        return body;
    }
}

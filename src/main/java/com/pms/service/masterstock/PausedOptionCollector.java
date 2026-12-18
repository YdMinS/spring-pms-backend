package com.pms.service.masterstock;

import com.pms.dto.response.PausedOptionView;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Collects the paused channel options of a human save for the response (FEATURE_2612_13 / D66 · R7).
 *
 * <p>Kept in the request attribute {@link #ATTRIBUTE}: {@code ProductStockSync} adds, {@code PausedOptionsResponseAdvice}
 * drains into {@code ResponseDTO.pausedOptions} on a success body. Outside a web request (batches, order sync) nothing
 * is kept.</p>
 *
 * <pre>
 * pausedOptionCollector.add(salePauseWriter.pausedOptions(masterIds));
 * List&lt;PausedOptionView&gt; options = pausedOptionCollector.drain();
 * </pre>
 *
 * <p>❌ Do not put these options into a response by hand — the advice does it for every endpoint.</p>
 */
@Component
public class PausedOptionCollector {

    public static final String ATTRIBUTE = "oclyx.pausedOptions";

    /** Adds the options to the current request, one entry per {@code listingOptionId}. No request = nothing. */
    public void add(List<PausedOptionView> options) {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null || options == null || options.isEmpty()) {
            return;
        }
        Map<Long, PausedOptionView> collected = new LinkedHashMap<>();
        current(attributes).forEach(view -> collected.put(view.listingOptionId(), view));
        options.forEach(view -> collected.putIfAbsent(view.listingOptionId(), view));
        attributes.setAttribute(ATTRIBUTE, new ArrayList<>(collected.values()), RequestAttributes.SCOPE_REQUEST);
    }

    /** Takes the collected options out of the request (empty when none). */
    public List<PausedOptionView> drain() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes == null) {
            return List.of();
        }
        List<PausedOptionView> options = current(attributes);
        attributes.removeAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return options;
    }

    @SuppressWarnings("unchecked")
    private static List<PausedOptionView> current(RequestAttributes attributes) {
        Object value = attributes.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        return value instanceof List<?> list ? (List<PausedOptionView>) list : List.of();
    }
}

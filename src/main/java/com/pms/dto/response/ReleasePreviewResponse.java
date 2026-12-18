package com.pms.dto.response;

import java.util.List;

/** Release confirmation preview (FEATURE_2612_13 / E2P · D67). */
public record ReleasePreviewResponse(List<ChannelPauseLine> channelPauses) {
}

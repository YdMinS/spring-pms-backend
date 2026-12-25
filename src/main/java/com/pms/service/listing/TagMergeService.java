package com.pms.service.listing;

import com.pms.domain.Platform;
import com.pms.domain.ProductListing;

import java.util.List;

/**
 * Tag master+channel combination and push-time history (33).
 *
 * <p>Combine order: channel tags first (order preserved), then the master tags appended in order — a master
 * tag already present on the channel is skipped (dedup across the two sets); the result is truncated to the
 * platform cap ({@link TagLimits}). On a successful push the merged snapshot is appended as a
 * {@code ProductListingTagRevision} <b>only if it differs from the latest one</b>. The UI always reads the
 * current values, never the revisions.</p>
 */
public interface TagMergeService {

    /**
     * Merge a cell's channel tags with its master tags (channel-first, master appended without duplicates)
     * and truncate to the platform cap. Null tag sets are treated as empty.
     */
    List<String> resolveTags(ProductListing cell);

    /**
     * The merged list before the platform cap is applied: channel tags first, then {@link #masterTags} appended
     * without duplicates (FEATURE_2612_18 / D4). {@link #resolveTags} is this list cut to {@link #tagLimit}.
     */
    List<String> mergeTags(ProductListing cell);

    /**
     * The master tags that apply to the cell, de-duplicated (FEATURE_2612_18 / D4). Empty when the cell has no master
     * or its tags use the market values.
     */
    List<String> masterTags(ProductListing cell);

    /** How many tags the platform takes; 0 = the market takes no search tags (FEATURE_2612_18 / D4). */
    int tagLimit(Platform platform);

    /** Order-preserving de-duplication that drops null/blank entries (a set is deduped internally only). */
    List<String> dedup(List<String> tags);

    /**
     * Append a new {@code ProductListingTagRevision} for the cell iff {@code merged} differs (order included)
     * from the latest recorded snapshot — an absent latest counts as different, so the first push records.
     */
    void recordRevisionIfChanged(ProductListing cell, List<String> merged);
}

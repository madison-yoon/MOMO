package com.momo.backend.dto.review;

/** Public review reaction counts and the optional authenticated viewer's reaction. */
public record ReviewReactionSummaryResponse(
        Long reviewId,
        long likeCount,
        long dislikeCount,
        Boolean myReaction
) {
}

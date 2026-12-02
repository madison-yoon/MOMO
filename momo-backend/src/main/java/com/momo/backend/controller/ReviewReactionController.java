package com.momo.backend.controller;

import com.momo.backend.dto.review.ReviewResponse;
import com.momo.backend.dto.review.ReviewReactionSummaryResponse;
import org.springframework.data.domain.Page;
import com.momo.backend.service.ReviewReactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import com.momo.backend.security.MemberPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/reviews")
@RequiredArgsConstructor
@Slf4j
public class ReviewReactionController {

    // 리뷰 좋아요/싫어요 기능을 처리하는 Service
    private final ReviewReactionService reactionService;

    // 로그인한 사용자의 리뷰 좋아요/싫어요 저장 및 변경
    @PutMapping("/{reviewId}/reaction")
    public ResponseEntity<Void> saveReaction(
            @PathVariable Long reviewId,
            @RequestBody Boolean liked,
            Authentication authentication) {

        reactionService.saveReactions(
                MemberPrincipal.requireUserId(authentication),
                reviewId,
                liked
        );

        return ResponseEntity.ok().build();
    }

    // 로그인한 사용자의 리뷰 반응 취소
    @DeleteMapping("/{reviewId}/reaction")
    public ResponseEntity<Void> deleteReaction(
            @PathVariable Long reviewId,
            Authentication authentication) {

        reactionService.deleteReaction(
                MemberPrincipal.requireUserId(authentication),
                reviewId
        );

        return ResponseEntity.noContent().build();
    }

    // 로그인 회원이 해당 리뷰에 남긴 반응 조회
    @GetMapping("/{reviewId}/reaction")
    public ResponseEntity<Boolean> getMyReaction(
            @PathVariable Long reviewId,
            Authentication authentication) {

        return ResponseEntity.ok(
                reactionService.getMyReaction(MemberPrincipal.requireUserId(authentication), reviewId)
        );
    }

    // 반응 수와 로그인 사용자의 반응 상태를 한 번의 요청·집계 쿼리로 조회한다.
    @GetMapping("/{reviewId}/reactions")
    public ResponseEntity<ReviewReactionSummaryResponse> getReactionCounts(
            @PathVariable Long reviewId,
            Authentication authentication) {

        return ResponseEntity.ok(reactionService.getReactionSummary(
                reviewId,
                MemberPrincipal.optionalUserId(authentication)
        ));
    }

    // 로그인한 회원이 좋아요한 리뷰 목록 조회
    @GetMapping("/me/liked")
    public ResponseEntity<Page<ReviewResponse>> getMyLikedReviews(
            Authentication authentication,
            @RequestParam(defaultValue = "0") int page
    ) {

        return ResponseEntity.ok(
                reactionService.getMyLikedReviews(
                        MemberPrincipal.requireUserId(authentication),
                        page
                )
        );
    }



}

package com.gc204.claimflow.intake.api;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import com.gc204.claimflow.intake.exception.ClaimConflictException;
import com.gc204.claimflow.intake.exception.ClaimNotFoundException;
import com.gc204.claimflow.intake.exception.ClaimValidationException;
import com.gc204.claimflow.intake.service.ClaimReadService;
import com.gc204.claimflow.intake.service.ClaimService;

@RestController
public class ClaimController {
    private final ClaimService claimService;
    private final ClaimReadService claimReadService;

    public ClaimController(ClaimService claimService, ClaimReadService claimReadService) {
        this.claimService = claimService;
        this.claimReadService = claimReadService;
    }

    @PostMapping("/claims")
    public ResponseEntity<ClaimResponse> submit(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody ClaimRequest request) {
        ClaimSubmission submission = claimService.submit(idempotencyKey, request);
        ClaimResponse body = submission.claim();
        if (submission.created()) {
            return ResponseEntity.created(URI.create("/claims/" + body.id())).body(body);
        }
        return ResponseEntity.ok(body);
    }

    @GetMapping("/claims/{id}")
    public ClaimResponse getClaim(@PathVariable UUID id) {
        return claimService.getClaim(id);
    }

    @GetMapping("/claims")
    public List<ClaimListItem> listClaims() {
        return claimReadService.listClaims();
    }

    @GetMapping("/claims/{id}/timeline")
    public ClaimTimelineResponse getTimeline(@PathVariable UUID id) {
        return claimReadService.getTimeline(id);
    }

    @ExceptionHandler(ClaimConflictException.class)
    public ResponseEntity<Map<String, String>> conflict(ClaimConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(ClaimNotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(ClaimNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", exception.getMessage()));
    }

    @ExceptionHandler(ClaimValidationException.class)
    public ResponseEntity<Map<String, String>> validation(ClaimValidationException exception) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", exception.getMessage()));
    }
}

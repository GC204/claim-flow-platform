package com.gc204.claimflow.adjudication.api;

import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.gc204.claimflow.adjudication.exception.DeadLetterNotFoundException;
import com.gc204.claimflow.adjudication.service.DeadLetterReplayService;
import com.gc204.claimflow.adjudication.service.DeadLetterService;

@RestController
@RequestMapping("/ops/dead-letters")
public class DeadLetterController {
    private final DeadLetterService deadLetterService;
    private final DeadLetterReplayService replayService;

    public DeadLetterController(DeadLetterService deadLetterService, DeadLetterReplayService replayService) {
        this.deadLetterService = deadLetterService;
        this.replayService = replayService;
    }

    @GetMapping
    public DeadLetterSummary list() {
        return deadLetterService.list();
    }

    @PostMapping("/{id}/replay")
    public ResponseEntity<Void> replay(@PathVariable UUID id) {
        replayService.replay(id);
        return ResponseEntity.accepted().build();
    }

    @ExceptionHandler(DeadLetterNotFoundException.class)
    public ResponseEntity<Map<String, String>> notFound(DeadLetterNotFoundException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", exception.getMessage()));
    }
}

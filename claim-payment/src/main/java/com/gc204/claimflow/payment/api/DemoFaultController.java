package com.gc204.claimflow.payment.api;

import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.gc204.claimflow.payment.service.DemoFault;

@RestController
@RequestMapping("/ops/payments/demo-fault")
public class DemoFaultController {
    private final DemoFault demoFault;

    public DemoFaultController(DemoFault demoFault) {
        this.demoFault = demoFault;
    }

    @GetMapping
    public DemoFaultStatus status() {
        return new DemoFaultStatus(
                demoFault.isEnabled(),
                demoFault.isArmed(),
                demoFault.failuresTriggered());
    }

    @PostMapping("/arm")
    public DemoFaultStatus arm() {
        demoFault.arm();
        return status();
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> disabled(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", exception.getMessage()));
    }
}

package com.example.wallet.controller;

import com.example.wallet.dto.AdjustmentRequest;
import com.example.wallet.dto.AdjustmentResponse;
import com.example.wallet.service.WalletService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/** NOTE: unauthenticated for now. Needs the ADMIN role and maker-checker once auth exists. */
@RestController
@RequestMapping("/admin")
public class AdminController {

    private final WalletService service;

    public AdminController(WalletService service) { this.service = service; }

    @PostMapping("/wallets/{id}/adjustments")
    public AdjustmentResponse adjust(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key,
            @Valid @RequestBody AdjustmentRequest req) {
        return service.adjust(id, req.direction(), req.amount(), req.reason(), key);
    }
}

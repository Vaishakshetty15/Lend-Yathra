package com.example.wallet.controller;

import com.example.wallet.dto.TransferRequest;
import com.example.wallet.dto.TransferResponse;
import com.example.wallet.service.WalletService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/transfers")
public class TransferController {

    private final WalletService service;

    public TransferController(WalletService service) { this.service = service; }

    @PostMapping
    public TransferResponse transfer(
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key,
            @Valid @RequestBody TransferRequest req) {
        return service.transfer(req.fromWalletId(), req.toWalletId(), req.amount(), key);
    }
}

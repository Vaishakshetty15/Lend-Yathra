package com.example.wallet.controller;

import com.example.wallet.dto.*;
import com.example.wallet.service.WalletService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/wallets")
public class WalletController {

    private final WalletService service;

    public WalletController(WalletService service) { this.service = service; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WalletResponse create(@Valid @RequestBody CreateWalletRequest req) {
        return service.createWallet(req.userId());
    }

    @GetMapping("/{id}/balance")
    public BalanceResponse balance(@PathVariable UUID id) {
        return service.getBalance(id);
    }

    @PostMapping("/{id}/credit")
    public TransactionResponse credit(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key,
            @Valid @RequestBody AmountRequest req) {
        return service.credit(id, req.amount(), key);
    }

    @PostMapping("/{id}/debit")
    public TransactionResponse debit(@PathVariable UUID id,
            @RequestHeader("Idempotency-Key") @NotBlank @Size(max = 100) String key,
            @Valid @RequestBody AmountRequest req) {
        return service.debit(id, req.amount(), key);
    }

    @GetMapping("/{id}/transactions")
    public PageResponse<TransactionResponse> transactions(@PathVariable UUID id,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return service.getTransactions(id, page, size);
    }
}

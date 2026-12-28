package com.example.wallet.dto;

import com.example.wallet.ledger.Direction;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/** direction is from the wallet's side: CREDIT adds money to it, DEBIT takes money out. */
public record AdjustmentRequest(
        @NotNull Direction direction,
        @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount,
        @NotBlank @Size(max = 255) String reason) {}

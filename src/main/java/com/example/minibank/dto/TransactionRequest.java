package com.example.minibank.dto;

import lombok.*;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class TransactionRequest {

    public static final int AMOUNT_INTEGER_DIGITS = 17;
    public static final int AMOUNT_FRACTION_DIGITS = 2;

    @NotBlank(message = "Account number is required")
    private String accountNumber;

    @NotNull(message = "Transaction amount is required")
    @Positive(message = "Amount must be greater than zero")
    @Digits(integer = AMOUNT_INTEGER_DIGITS, fraction = AMOUNT_FRACTION_DIGITS,
            message = "Amount must have at most {integer} integer digits and {fraction} decimal places")
    private BigDecimal amount;

    private String targetAccountNumber;
}
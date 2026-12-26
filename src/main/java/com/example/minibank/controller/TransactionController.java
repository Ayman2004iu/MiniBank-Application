package com.example.minibank.controller;

import com.example.minibank.dto.TransactionRequest;
import com.example.minibank.dto.TransactionResponse;
import com.example.minibank.service.TransactionService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
    private static final String IDEMPOTENCY_KEY_DESCRIPTION =
            "Unique per transaction (e.g. a UUID). Reuse it only to retry the same request.";

    private final TransactionService transactionService;

    public TransactionController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    @PostMapping("/deposit")
    public ResponseEntity<TransactionResponse> deposit(
            @Valid @RequestBody TransactionRequest dto,
            @Parameter(required = true, description = IDEMPOTENCY_KEY_DESCRIPTION)
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            Authentication auth) {
        return ResponseEntity.ok(transactionService.deposit(dto, auth.getName(), idempotencyKey));
    }

    @PostMapping("/withdraw")
    public ResponseEntity<TransactionResponse> withdraw(
            @Valid @RequestBody TransactionRequest dto,
            @Parameter(required = true, description = IDEMPOTENCY_KEY_DESCRIPTION)
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            Authentication auth) {
        return ResponseEntity.ok(transactionService.withdraw(dto, auth.getName(), idempotencyKey));
    }

    @PostMapping("/transfer")
    public ResponseEntity<TransactionResponse> transfer(
            @Valid @RequestBody TransactionRequest dto,
            @Parameter(required = true, description = IDEMPOTENCY_KEY_DESCRIPTION)
            @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey,
            Authentication auth) {
        return ResponseEntity.ok(transactionService.transfer(dto, auth.getName(), idempotencyKey));
    }

    @GetMapping("/history/{accountNumber}")
    public ResponseEntity<Page<TransactionResponse>> history(
            @PathVariable String accountNumber,
            Authentication auth,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        size = Math.min(size, 100);
        return ResponseEntity.ok(transactionService.history(accountNumber, auth.getName(), page, size));
    }

    @GetMapping("/history/admin")
    @PreAuthorize("hasRole('ADMIN')")
    public ResponseEntity<Page<TransactionResponse>> getAllHistory(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        size = Math.min(size, 100);
        return ResponseEntity.ok(transactionService.getAllHistory(page, size));
    }
}

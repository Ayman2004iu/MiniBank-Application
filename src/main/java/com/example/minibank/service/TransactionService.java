package com.example.minibank.service;

import com.example.minibank.dto.TransactionRequest;
import com.example.minibank.dto.TransactionResponse;
import org.springframework.data.domain.Page;

public interface TransactionService {
    TransactionResponse deposit(TransactionRequest dto, String email, String idempotencyKey);
    TransactionResponse withdraw(TransactionRequest dto, String email, String idempotencyKey);
    TransactionResponse transfer(TransactionRequest dto, String email, String idempotencyKey);
    Page<TransactionResponse> history(String accountNumber, String email, int page, int size);
    Page<TransactionResponse> getAllHistory(int page, int size);
}

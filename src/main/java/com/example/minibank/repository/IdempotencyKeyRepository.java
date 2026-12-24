package com.example.minibank.repository;

import com.example.minibank.model.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {

    Optional<IdempotencyKey> findByUserEmailAndKeyHash(String userEmail, String keyHash);
}

package com.example.minibank.service.impl;

import com.example.minibank.dto.TransactionRequest;
import com.example.minibank.dto.TransactionResponse;
import com.example.minibank.exception.DailyTransferLimitExceededException;
import com.example.minibank.exception.IdempotencyConflictException;
import com.example.minibank.exception.InsufficientFundsException;
import com.example.minibank.exception.ResourceNotFoundException;
import com.example.minibank.exception.SameAccountTransferException;
import com.example.minibank.exception.TransactionLimitExceededException;
import com.example.minibank.exception.UnauthorizedAccountAccessException;
import com.example.minibank.model.Account;
import com.example.minibank.model.IdempotencyKey;
import com.example.minibank.model.IdempotencyStatus;
import com.example.minibank.model.TransactionRecord;
import com.example.minibank.model.TransactionType;
import com.example.minibank.repository.AccountRepository;
import com.example.minibank.repository.IdempotencyKeyRepository;
import com.example.minibank.repository.TransactionRepository;
import com.example.minibank.service.TransactionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
@Service
public class TransactionServiceImpl implements TransactionService {

    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    private final AccountRepository accountRepository;
    private final TransactionRepository transactionRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;

    @Value("${app.transaction.limits.max-withdraw-amount}")
    private BigDecimal maxWithdrawAmount;

    @Value("${app.transaction.limits.max-transfer-amount}")
    private BigDecimal maxTransferAmount;

    @Value("${app.transaction.limits.max-daily-transfers}")
    private int maxDailyTransfers;

    public TransactionServiceImpl(AccountRepository accountRepository,
                                  TransactionRepository transactionRepository,
                                  IdempotencyKeyRepository idempotencyKeyRepository,
                                  ObjectMapper objectMapper) {
        this.accountRepository = accountRepository;
        this.transactionRepository = transactionRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public TransactionResponse deposit(TransactionRequest dto, String email, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        validateAmountScale(dto.getAmount());

        log.info("Deposit attempt: amount={} account={} user={}", dto.getAmount(), dto.getAccountNumber(), email);

        return executeIdempotently(TransactionType.DEPOSIT, dto, email, idempotencyKey,
                () -> performDeposit(dto, email));
    }

    private TransactionResponse performDeposit(TransactionRequest dto, String email) {
        Account acc = findAccountForUpdate(dto.getAccountNumber());
        validateOwnership(acc, email, dto.getAccountNumber());

        acc.setBalance(acc.getBalance().add(dto.getAmount()));
        accountRepository.save(acc);

        TransactionRecord tr = saveTransaction(acc, TransactionType.DEPOSIT, dto.getAmount(), "Deposit operation");

        log.info("Deposit successful: amount={} account={}", dto.getAmount(), dto.getAccountNumber());
        return mapToResponse(tr);
    }

    @Override
    @Transactional
    public TransactionResponse withdraw(TransactionRequest dto, String email, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        validateAmountScale(dto.getAmount());

        log.info("Withdraw attempt: amount={} account={} user={}", dto.getAmount(), dto.getAccountNumber(), email);

        return executeIdempotently(TransactionType.WITHDRAW, dto, email, idempotencyKey,
                () -> performWithdraw(dto, email));
    }

    private TransactionResponse performWithdraw(TransactionRequest dto, String email) {
        Account acc = findAccountForUpdate(dto.getAccountNumber());
        validateOwnership(acc, email, dto.getAccountNumber());

        if (dto.getAmount().compareTo(maxWithdrawAmount) > 0) {
            throw new TransactionLimitExceededException("WITHDRAW", maxWithdrawAmount);
        }

        validateBalance(acc, dto);

        acc.setBalance(acc.getBalance().subtract(dto.getAmount()));
        accountRepository.save(acc);

        TransactionRecord tr = saveTransaction(acc, TransactionType.WITHDRAW, dto.getAmount(), "Withdraw operation");

        log.info("Withdraw successful: amount={} account={}", dto.getAmount(), dto.getAccountNumber());
        return mapToResponse(tr);
    }


    @Override
    @Transactional
    public TransactionResponse transfer(TransactionRequest dto, String email, String idempotencyKey) {
        validateIdempotencyKey(idempotencyKey);
        validateAmountScale(dto.getAmount());

        log.info("Transfer attempt: amount={} from={} to={} user={}",
                dto.getAmount(), dto.getAccountNumber(), dto.getTargetAccountNumber(), email);

        if (dto.getTargetAccountNumber() == null || dto.getTargetAccountNumber().isBlank()) {
            throw new IllegalArgumentException("Target account number is required for transfer");
        }

        if (dto.getAccountNumber().equals(dto.getTargetAccountNumber())) {
            throw new SameAccountTransferException();
        }

        return executeIdempotently(TransactionType.TRANSFER, dto, email, idempotencyKey,
                () -> performTransfer(dto, email));
    }

    private TransactionResponse performTransfer(TransactionRequest dto, String email) {
        if (dto.getAmount().compareTo(maxTransferAmount) > 0) {
            throw new TransactionLimitExceededException("TRANSFER", maxTransferAmount);
        }

        long todayTransfers = transactionRepository.countByAccountNumberAndTypeAndTimestampAfter(
                dto.getAccountNumber(), TransactionType.TRANSFER, LocalDateTime.now().toLocalDate().atStartOfDay());

        if (todayTransfers >= maxDailyTransfers) {
            throw new DailyTransferLimitExceededException(maxDailyTransfers);
        }

        Account from;
        Account to;

        if (dto.getAccountNumber().compareTo(dto.getTargetAccountNumber()) < 0) {
            from = findAccountForUpdate(dto.getAccountNumber());
            to = findAccountForUpdate(dto.getTargetAccountNumber());
        } else {
            to = findAccountForUpdate(dto.getTargetAccountNumber());
            from = findAccountForUpdate(dto.getAccountNumber());
        }

        validateOwnership(from, email, dto.getAccountNumber());
        validateBalance(from, dto);

        from.setBalance(from.getBalance().subtract(dto.getAmount()));
        to.setBalance(to.getBalance().add(dto.getAmount()));

        accountRepository.save(from);
        accountRepository.save(to);

        TransactionRecord tr = saveTransaction(from, TransactionType.TRANSFER, dto.getAmount(),
                "to:" + to.getAccountNumber());

        log.info("Transfer successful: amount={} from={} to={}", dto.getAmount(), dto.getAccountNumber(), dto.getTargetAccountNumber());
        return mapToResponse(tr);
    }

    @Override
    public Page<TransactionResponse> history(String accountNumber, String email, int page, int size) {
        Account acc = accountRepository.findByAccountNumber(accountNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found: " + accountNumber));

        validateOwnership(acc, email, accountNumber);

        Pageable pageable = PageRequest.of(page, size, Sort.by("timestamp").descending());
        return transactionRepository.findByAccount_AccountNumber(accountNumber, pageable)
                .map(this::mapToResponse);
    }

    @Override
    public Page<TransactionResponse> getAllHistory(int page, int size) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("timestamp").descending());
        return transactionRepository.findAll(pageable)
                .map(this::mapToResponse);
    }

    private void validateAmountScale(BigDecimal amount) {
        if (amount.scale() > TransactionRequest.AMOUNT_FRACTION_DIGITS) {
            throw new IllegalArgumentException(
                    "Amount must have at most " + TransactionRequest.AMOUNT_FRACTION_DIGITS + " decimal places");
        }
    }

    private void validateIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Idempotency-Key header is required");
        }
        if (idempotencyKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new IllegalArgumentException(
                    "Idempotency-Key header must not exceed " + MAX_IDEMPOTENCY_KEY_LENGTH + " characters");
        }
    }

    private TransactionResponse executeIdempotently(TransactionType operation, TransactionRequest dto, String email,
                                                    String idempotencyKey, Supplier<TransactionResponse> action) {
        String keyHash = sha256Hex(idempotencyKey);
        String requestHash = computeRequestHash(operation, dto, email);

        Optional<IdempotencyKey> existing = idempotencyKeyRepository.findByUserEmailAndKeyHash(email, keyHash);
        if (existing.isPresent()) {
            return replay(existing.get(), matchesStoredRequest(existing.get(), operation, requestHash, dto, email));
        }

        IdempotencyKey idempotencyRecord = reserveIdempotencyKey(email, keyHash, requestHash);

        TransactionResponse response = action.get();

        idempotencyRecord.setResponseBody(toJson(response));
        idempotencyRecord.setStatus(IdempotencyStatus.COMPLETED);
        return response;
    }

    private boolean matchesStoredRequest(IdempotencyKey record, TransactionType operation, String requestHash,
                                         TransactionRequest dto, String email) {
        return record.getRequestHash().equals(requestHash)
                || (operation == TransactionType.TRANSFER
                && record.getRequestHash().equals(computeLegacyTransferHash(dto, email)));
    }

    private TransactionResponse replay(IdempotencyKey record, boolean sameRequest) {
        if (!sameRequest) {
            throw new IdempotencyConflictException("Idempotency-Key was already used with a different request");
        }
        if (record.getStatus() != IdempotencyStatus.COMPLETED) {
            throw new IdempotencyConflictException("A request with this Idempotency-Key is still in progress");
        }
        log.info("Idempotent replay: returning stored response, operation not executed again");
        try {
            return objectMapper.readValue(record.getResponseBody(), TransactionResponse.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Stored idempotent response is unreadable", e);
        }
    }

    private IdempotencyKey reserveIdempotencyKey(String email, String keyHash, String requestHash) {
        IdempotencyKey record = IdempotencyKey.builder()
                .userEmail(email)
                .keyHash(keyHash)
                .requestHash(requestHash)
                .status(IdempotencyStatus.IN_PROGRESS)
                .build();
        try {
            return idempotencyKeyRepository.saveAndFlush(record);
        } catch (DataIntegrityViolationException | PessimisticLockingFailureException e) {
            throw new IdempotencyConflictException(
                    "A request with this Idempotency-Key is already being processed, retry shortly");
        }
    }

    private static String computeRequestHash(TransactionType operation, TransactionRequest dto, String email) {
        String targetAccountNumber = operation == TransactionType.TRANSFER ? dto.getTargetAccountNumber() : "";
        return hashFields(operation.name(), email, dto.getAccountNumber(), targetAccountNumber, canonicalAmount(dto));
    }

    private static String computeLegacyTransferHash(TransactionRequest dto, String email) {
        return hashFields(email, dto.getAccountNumber(), dto.getTargetAccountNumber(), canonicalAmount(dto));
    }

    private static String canonicalAmount(TransactionRequest dto) {
        return dto.getAmount().stripTrailingZeros().toString();
    }

    private static String hashFields(String... fields) {
        String canonical = Arrays.stream(fields)
                .map(value -> value.length() + ":" + value)
                .collect(Collectors.joining());
        return sha256Hex(canonical);
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    private String toJson(TransactionResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize transaction response", e);
        }
    }

    private Account findAccountForUpdate(String accountNumber) {
        return accountRepository.findByAccountNumberForUpdate(accountNumber)
                .orElseThrow(() -> new ResourceNotFoundException("Account not found: " + accountNumber));
    }

    private void validateOwnership(Account acc, String email, String accountNumber) {
        if (!acc.getOwner().getEmail().equals(email)) {
            log.warn("Unauthorized access attempt: account={} user={}", accountNumber, email);
            throw new UnauthorizedAccountAccessException(accountNumber);
        }
    }

    private void validateBalance(Account acc, TransactionRequest dto) {
        if (acc.getBalance().compareTo(dto.getAmount()) < 0) {
            log.warn("Insufficient funds: account={} available={} requested={}",
                    acc.getAccountNumber(), acc.getBalance(), dto.getAmount());
            throw new InsufficientFundsException(acc.getAccountNumber(), acc.getBalance(), dto.getAmount());
        }
    }

    private TransactionRecord saveTransaction(Account acc, TransactionType type, BigDecimal amount, String note) {
        TransactionRecord tr = TransactionRecord.builder()
                .account(acc)
                .type(type)
                .amount(amount)
                .note(note)
                .build();
        return transactionRepository.save(tr);
    }

    private TransactionResponse mapToResponse(TransactionRecord tr) {
        return TransactionResponse.builder()
                .id(tr.getId())
                .type(tr.getType())
                .amount(tr.getAmount())
                .note(tr.getNote())
                .timestamp(tr.getTimestamp())
                .build();
    }
}

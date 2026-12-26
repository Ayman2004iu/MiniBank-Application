package com.example.minibank.service.impl;

import com.example.minibank.dto.TransactionRequest;
import com.example.minibank.dto.TransactionResponse;
import com.example.minibank.exception.DailyTransferLimitExceededException;
import com.example.minibank.exception.IdempotencyConflictException;
import com.example.minibank.exception.InsufficientFundsException;
import com.example.minibank.exception.SameAccountTransferException;
import com.example.minibank.exception.TransactionLimitExceededException;
import com.example.minibank.exception.UnauthorizedAccountAccessException;
import com.example.minibank.model.Account;
import com.example.minibank.model.IdempotencyKey;
import com.example.minibank.model.IdempotencyStatus;
import com.example.minibank.model.Role;
import com.example.minibank.model.TransactionRecord;
import com.example.minibank.model.TransactionType;
import com.example.minibank.model.User;
import com.example.minibank.repository.AccountRepository;
import com.example.minibank.repository.IdempotencyKeyRepository;
import com.example.minibank.repository.TransactionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TransactionServiceImplTest {

    @Mock
    private AccountRepository accountRepository;

    @Mock
    private TransactionRepository transactionRepository;

    @Mock
    private IdempotencyKeyRepository idempotencyKeyRepository;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @InjectMocks
    private TransactionServiceImpl transactionService;

    private User user;
    private Account account;
    private Account targetAccount;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(transactionService, "maxWithdrawAmount", BigDecimal.valueOf(10000));
        ReflectionTestUtils.setField(transactionService, "maxTransferAmount", BigDecimal.valueOf(50000));
        ReflectionTestUtils.setField(transactionService, "maxDailyTransfers", 5);

        user = User.builder()
                .id(1L)
                .username("ayman")
                .email("ayman@test.com")
                .password("encodedPassword")
                .role(Role.USER)
                .build();

        account = Account.builder()
                .id(1L)
                .owner(user)
                .accountNumber("MB00000000000001")
                .balance(BigDecimal.valueOf(5000))
                .build();

        targetAccount = Account.builder()
                .id(2L)
                .owner(user)
                .accountNumber("MB00000000000002")
                .balance(BigDecimal.valueOf(1000))
                .build();
    }


    @Test
    void deposit_Success() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), null);
        TransactionRecord savedTr = buildTransactionRecord(TransactionType.DEPOSIT, BigDecimal.valueOf(500));

        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(accountRepository.save(any())).thenReturn(account);
        when(transactionRepository.save(any())).thenReturn(savedTr);

        TransactionResponse response = transactionService.deposit(req, "ayman@test.com", "key-1");

        assertThat(response.getType()).isEqualTo(TransactionType.DEPOSIT);
        assertThat(response.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(500));
    }

    @Test
    void deposit_ThrowsException_WhenUnauthorized() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), null);

        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> transactionService.deposit(req, "other@test.com", "key-1"))
                .isInstanceOf(UnauthorizedAccountAccessException.class);
    }


    @Test
    void withdraw_Success() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), null);
        TransactionRecord savedTr = buildTransactionRecord(TransactionType.WITHDRAW, BigDecimal.valueOf(500));

        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(accountRepository.save(any())).thenReturn(account);
        when(transactionRepository.save(any())).thenReturn(savedTr);

        TransactionResponse response = transactionService.withdraw(req, "ayman@test.com", "key-1");

        assertThat(response.getType()).isEqualTo(TransactionType.WITHDRAW);
        assertThat(response.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(500));
    }

    @Test
    void withdraw_ThrowsException_WhenInsufficientFunds() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(9000), null);

        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> transactionService.withdraw(req, "ayman@test.com", "key-1"))
                .isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void withdraw_ThrowsException_WhenExceedsLimit() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(15000), null);

        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> transactionService.withdraw(req, "ayman@test.com", "key-1"))
                .isInstanceOf(TransactionLimitExceededException.class)
                .hasMessageContaining("10000");
    }


    @Test
    void transfer_Success() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), "MB00000000000002");
        TransactionRecord savedTr = buildTransactionRecord(TransactionType.TRANSFER, BigDecimal.valueOf(500));

        when(transactionRepository.countByAccountNumberAndTypeAndTimestampAfter(
                eq("MB00000000000001"), eq(TransactionType.TRANSFER), any())).thenReturn(0L);
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000002")).thenReturn(Optional.of(targetAccount));
        when(accountRepository.save(any())).thenReturn(account);
        when(transactionRepository.save(any())).thenReturn(savedTr);
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TransactionResponse response = transactionService.transfer(req, "ayman@test.com", "key-1");

        assertThat(response.getType()).isEqualTo(TransactionType.TRANSFER);
        assertThat(response.getAmount()).isEqualByComparingTo(BigDecimal.valueOf(500));
    }

    @Test
    void transfer_ThrowsException_WhenSameAccount() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), "MB00000000000001");

        assertThatThrownBy(() -> transactionService.transfer(req, "ayman@test.com", "key-1"))
                .isInstanceOf(SameAccountTransferException.class);
    }

    @Test
    void transfer_ThrowsException_WhenExceedsAmountLimit() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(60000), "MB00000000000002");

        assertThatThrownBy(() -> transactionService.transfer(req, "ayman@test.com", "key-1"))
                .isInstanceOf(TransactionLimitExceededException.class)
                .hasMessageContaining("50000");
    }

    @Test
    void transfer_ThrowsException_WhenExceedsDailyLimit() {
        TransactionRequest req = new TransactionRequest("MB00000000000001", BigDecimal.valueOf(500), "MB00000000000002");

        when(transactionRepository.countByAccountNumberAndTypeAndTimestampAfter(
                eq("MB00000000000001"), eq(TransactionType.TRANSFER), any())).thenReturn(5L);

        assertThatThrownBy(() -> transactionService.transfer(req, "ayman@test.com", "key-1"))
                .isInstanceOf(DailyTransferLimitExceededException.class)
                .hasMessageContaining("5");
    }


    @Test
    void transfer_StoresCompletedRecordWithResponse() {
        stubSuccessfulTransfer();

        transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1");

        IdempotencyKey saved = capturedRecord();
        assertThat(saved.getUserEmail()).isEqualTo("ayman@test.com");
        assertThat(saved.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        assertThat(saved.getKeyHash()).hasSize(64);
        assertThat(saved.getRequestHash()).hasSize(64);
        assertThat(saved.getResponseBody()).contains("TRANSFER");
    }

    @Test
    void transfer_ReplaysStoredResponse_WithoutTouchingBalances() {
        stubSuccessfulTransfer();
        TransactionResponse first = transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1");
        IdempotencyKey saved = capturedRecord();
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash("ayman@test.com", saved.getKeyHash()))
                .thenReturn(Optional.of(saved));
        clearInvocations(accountRepository, transactionRepository, idempotencyKeyRepository);

        TransactionResponse replay = transactionService.transfer(transferRequest("500.00"), "ayman@test.com", "key-1");

        assertThat(replay).isEqualTo(first);
        assertThat(account.getBalance()).isEqualByComparingTo("4500");
        assertThat(targetAccount.getBalance()).isEqualByComparingTo("1500");
        verifyNoInteractions(accountRepository, transactionRepository);
        verify(idempotencyKeyRepository, never()).saveAndFlush(any());
    }

    @Test
    void transfer_ThrowsConflict_WhenKeyReusedWithDifferentPayload() {
        stubSuccessfulTransfer();
        transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1");
        IdempotencyKey saved = capturedRecord();
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash("ayman@test.com", saved.getKeyHash()))
                .thenReturn(Optional.of(saved));
        clearInvocations(accountRepository, transactionRepository);

        assertThatThrownBy(() -> transactionService.transfer(transferRequest("700"), "ayman@test.com", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("different request");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void transfer_ThrowsConflict_WhenStoredRequestIsInProgress() {
        stubSuccessfulTransfer();
        transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1");
        IdempotencyKey saved = capturedRecord();
        saved.setStatus(IdempotencyStatus.IN_PROGRESS);
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash("ayman@test.com", saved.getKeyHash()))
                .thenReturn(Optional.of(saved));
        clearInvocations(accountRepository, transactionRepository);

        assertThatThrownBy(() -> transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("in progress");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void transfer_ThrowsConflict_WhenUniqueConstraintIsViolated() {
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class);

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void transfer_DoesNotCompleteRecord_WhenTransferFails() {
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000002")).thenReturn(Optional.of(targetAccount));

        assertThatThrownBy(() -> transactionService.transfer(transferRequest("9000"), "ayman@test.com", "key-1"))
                .isInstanceOf(InsufficientFundsException.class);

        IdempotencyKey saved = capturedRecord();
        assertThat(saved.getStatus()).isEqualTo(IdempotencyStatus.IN_PROGRESS);
        assertThat(saved.getResponseBody()).isNull();
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void transfer_ThrowsException_WhenIdempotencyKeyIsMissing(String key) {
        assertThatThrownBy(() -> transactionService.transfer(transferRequest("500"), "ayman@test.com", key))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Idempotency-Key");

        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @Test
    void transfer_ThrowsException_WhenIdempotencyKeyIsTooLong() {
        assertThatThrownBy(() -> transactionService.transfer(transferRequest("500"), "ayman@test.com", "a".repeat(256)))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }


    @ParameterizedTest
    @ValueSource(strings = {"0.001", "0.005", "10.999", "100.500"})
    void deposit_ThrowsException_WhenAmountHasMoreThanTwoDecimals(String amount) {
        TransactionRequest req = new TransactionRequest("MB00000000000001", new BigDecimal(amount), null);

        assertThatThrownBy(() -> transactionService.deposit(req, "ayman@test.com", "key-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 decimal places");

        assertThat(account.getBalance()).isEqualByComparingTo("5000");
        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.001", "0.005", "10.999", "100.500"})
    void withdraw_ThrowsException_WhenAmountHasMoreThanTwoDecimals(String amount) {
        TransactionRequest req = new TransactionRequest("MB00000000000001", new BigDecimal(amount), null);

        assertThatThrownBy(() -> transactionService.withdraw(req, "ayman@test.com", "key-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 decimal places");

        assertThat(account.getBalance()).isEqualByComparingTo("5000");
        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.001", "0.005", "10.999", "100.500"})
    void transfer_ThrowsException_WhenAmountHasMoreThanTwoDecimals(String amount) {
        assertThatThrownBy(() -> transactionService.transfer(transferRequest(amount), "ayman@test.com", "key-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2 decimal places");

        assertThat(account.getBalance()).isEqualByComparingTo("5000");
        assertThat(targetAccount.getBalance()).isEqualByComparingTo("1000");
        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0.01", "10.5", "10.50", "100", "1E+2"})
    void deposit_AcceptsAmountWithUpToTwoDecimals(String amount) {
        TransactionRequest req = new TransactionRequest("MB00000000000001", new BigDecimal(amount), null);
        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(transactionRepository.save(any(TransactionRecord.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        TransactionResponse response = transactionService.deposit(req, "ayman@test.com", "key-1");

        assertThat(response.getAmount()).isEqualByComparingTo(amount);
        assertThat(account.getBalance()).isEqualByComparingTo(new BigDecimal("5000").add(new BigDecimal(amount)));
    }

    @Test
    void withdraw_AcceptsAmountEqualToBalanceAndLimit_RegardlessOfScale() {
        account.setBalance(new BigDecimal("10000"));
        TransactionRequest req = new TransactionRequest("MB00000000000001", new BigDecimal("10000.00"), null);
        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(transactionRepository.save(any(TransactionRecord.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        transactionService.withdraw(req, "ayman@test.com", "key-1");

        assertThat(account.getBalance()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    void transfer_MovesExactlyOneCent() {
        stubSuccessfulTransfer();

        transactionService.transfer(transferRequest("0.01"), "ayman@test.com", "key-1");

        assertThat(account.getBalance()).isEqualByComparingTo("4999.99");
        assertThat(targetAccount.getBalance()).isEqualByComparingTo("1000.01");
    }


    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_StoresCompletedRecordWithResponse(TransactionType operation) {
        stubSuccessfulOperation();

        perform(operation, "500", "key-1");

        IdempotencyKey saved = capturedRecord();
        assertThat(saved.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        assertThat(saved.getKeyHash()).hasSize(64);
        assertThat(saved.getRequestHash()).hasSize(64);
        assertThat(saved.getResponseBody()).contains(operation.name());
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ReplaysStoredResponse_WithoutTouchingBalances(TransactionType operation) {
        stubSuccessfulOperation();
        TransactionResponse first = perform(operation, "500", "key-1");
        BigDecimal balanceAfterFirst = account.getBalance();
        storedForLaterLookups(capturedRecord());

        TransactionResponse replay = perform(operation, "500.00", "key-1");

        assertThat(replay).isEqualTo(first);
        assertThat(account.getBalance()).isEqualByComparingTo(balanceAfterFirst);
        verifyNoInteractions(accountRepository, transactionRepository);
        verify(idempotencyKeyRepository, never()).saveAndFlush(any());
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ThrowsConflict_WhenKeyReusedWithDifferentAmount(TransactionType operation) {
        stubSuccessfulOperation();
        perform(operation, "500", "key-1");
        storedForLaterLookups(capturedRecord());

        assertThatThrownBy(() -> perform(operation, "700", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("different request");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ThrowsConflict_WhenStoredRequestIsInProgress(TransactionType operation) {
        stubSuccessfulOperation();
        perform(operation, "500", "key-1");
        IdempotencyKey saved = capturedRecord();
        saved.setStatus(IdempotencyStatus.IN_PROGRESS);
        storedForLaterLookups(saved);

        assertThatThrownBy(() -> perform(operation, "500", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("in progress");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ThrowsConflict_WhenUniqueConstraintIsViolated(TransactionType operation) {
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenThrow(new DataIntegrityViolationException("duplicate key"));

        assertThatThrownBy(() -> perform(operation, "500", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class);

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ThrowsConflict_WhenReservationCannotAcquireLock(TransactionType operation) {
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenThrow(new CannotAcquireLockException("lock wait timeout"));

        assertThatThrownBy(() -> perform(operation, "500", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class);

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void withdraw_DoesNotCompleteRecord_WhenWithdrawFails() {
        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));

        assertThatThrownBy(() -> perform(TransactionType.WITHDRAW, "9000", "key-1"))
                .isInstanceOf(InsufficientFundsException.class);

        IdempotencyKey saved = capturedRecord();
        assertThat(saved.getStatus()).isEqualTo(IdempotencyStatus.IN_PROGRESS);
        assertThat(saved.getResponseBody()).isNull();
    }

    @Test
    void key_ThrowsConflict_WhenReusedAcrossOperations() {
        stubSuccessfulOperation();
        perform(TransactionType.DEPOSIT, "500", "key-1");
        storedForLaterLookups(capturedRecord());

        assertThatThrownBy(() -> perform(TransactionType.WITHDRAW, "500", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("different request");
        assertThatThrownBy(() -> transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class)
                .hasMessageContaining("different request");

        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "MB00000000000002"})
    void deposit_IgnoresTargetAccountNumberWhenMatchingRequests(String target) {
        stubSuccessfulOperation();
        TransactionResponse first = perform(TransactionType.DEPOSIT, "500", "key-1");
        storedForLaterLookups(capturedRecord());

        TransactionResponse replay = transactionService.deposit(
                new TransactionRequest("MB00000000000001", new BigDecimal("500"), target), "ayman@test.com", "key-1");

        assertThat(replay).isEqualTo(first);
        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void depositAndWithdraw_ThrowException_WhenIdempotencyKeyIsMissing(String key) {
        for (TransactionType operation : new TransactionType[]{TransactionType.DEPOSIT, TransactionType.WITHDRAW}) {
            assertThatThrownBy(() -> perform(operation, "500", key))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Idempotency-Key");
        }

        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_ThrowsException_WhenIdempotencyKeyIsTooLong(TransactionType operation) {
        assertThatThrownBy(() -> perform(operation, "500", "a".repeat(256)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("255");

        verifyNoInteractions(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    @ParameterizedTest
    @EnumSource(value = TransactionType.class, names = {"DEPOSIT", "WITHDRAW"})
    void operation_AcceptsKeyOfMaximumLength(TransactionType operation) {
        stubSuccessfulOperation();

        perform(operation, "500", "a".repeat(255));

        assertThat(capturedRecord().getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
    }

    @Test
    void transfer_ReplaysRecordStoredWithPreviousHashFormat() {
        IdempotencyKey stored = previousFormatTransferRecord();
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash(eq("ayman@test.com"), any()))
                .thenReturn(Optional.of(stored));

        TransactionResponse replay = transactionService.transfer(transferRequest("500"), "ayman@test.com", "key-1");

        assertThat(replay.getId()).isEqualTo(7L);
        assertThat(replay.getType()).isEqualTo(TransactionType.TRANSFER);
        verifyNoInteractions(accountRepository, transactionRepository);
    }

    @Test
    void transfer_ThrowsConflict_WhenPreviousHashFormatRecordHasDifferentAmount() {
        IdempotencyKey stored = previousFormatTransferRecord();
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash(eq("ayman@test.com"), any()))
                .thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> transactionService.transfer(transferRequest("700"), "ayman@test.com", "key-1"))
                .isInstanceOf(IdempotencyConflictException.class);

        verifyNoInteractions(accountRepository, transactionRepository);
    }


    private IdempotencyKey previousFormatTransferRecord() {
        return IdempotencyKey.builder()
                .userEmail("ayman@test.com")
                .requestHash("31803d4a179fdaf2f6ad1b8b4992a6c7bcb73f2efd164ca3bc32ccd561128d42")
                .status(IdempotencyStatus.COMPLETED)
                .responseBody("{\"id\":7,\"type\":\"TRANSFER\",\"amount\":500}")
                .build();
    }

    private TransactionResponse perform(TransactionType operation, String amount, String key) {
        TransactionRequest req = new TransactionRequest("MB00000000000001", new BigDecimal(amount), null);
        return operation == TransactionType.DEPOSIT
                ? transactionService.deposit(req, "ayman@test.com", key)
                : transactionService.withdraw(req, "ayman@test.com", key);
    }

    private void stubSuccessfulOperation() {
        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(transactionRepository.save(any(TransactionRecord.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private void storedForLaterLookups(IdempotencyKey saved) {
        when(idempotencyKeyRepository.findByUserEmailAndKeyHash("ayman@test.com", saved.getKeyHash()))
                .thenReturn(Optional.of(saved));
        clearInvocations(accountRepository, transactionRepository, idempotencyKeyRepository);
    }

    private TransactionRequest transferRequest(String amount) {
        return new TransactionRequest("MB00000000000001", new BigDecimal(amount), "MB00000000000002");
    }

    private void stubSuccessfulTransfer() {
        TransactionRecord savedTr = buildTransactionRecord(TransactionType.TRANSFER, BigDecimal.valueOf(500));
        stubReservation();
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000001")).thenReturn(Optional.of(account));
        when(accountRepository.findByAccountNumberForUpdate("MB00000000000002")).thenReturn(Optional.of(targetAccount));
        when(transactionRepository.save(any())).thenReturn(savedTr);
    }

    private void stubReservation() {
        when(idempotencyKeyRepository.saveAndFlush(any(IdempotencyKey.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private IdempotencyKey capturedRecord() {
        ArgumentCaptor<IdempotencyKey> captor = ArgumentCaptor.forClass(IdempotencyKey.class);
        verify(idempotencyKeyRepository).saveAndFlush(captor.capture());
        return captor.getValue();
    }

    private TransactionRecord buildTransactionRecord(TransactionType type, BigDecimal amount) {
        return TransactionRecord.builder()
                .id(1L)
                .account(account)
                .type(type)
                .amount(amount)
                .note(type.name().toLowerCase() + " operation")
                .build();
    }
}

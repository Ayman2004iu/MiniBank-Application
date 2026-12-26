package com.example.minibank.controller;

import com.example.minibank.dto.AccountRequest;
import com.example.minibank.dto.LoginRequest;
import com.example.minibank.dto.RegisterRequest;
import com.example.minibank.dto.TransactionRequest;
import com.example.minibank.repository.AccountRepository;
import com.example.minibank.repository.IdempotencyKeyRepository;
import com.example.minibank.repository.TransactionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class TransactionControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;

    private String token;
    private String accountNumber;

    @BeforeEach
    void setUp() throws Exception {
        RegisterRequest registerReq = new RegisterRequest("ayman", "ayman@test.com", "password123");
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(registerReq)));

        LoginRequest loginReq = new LoginRequest("ayman@test.com", "password123");
        MvcResult loginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andReturn();

        token = objectMapper.readTree(loginResult.getResponse().getContentAsString())
                .get("token").asText();

        AccountRequest accountReq = new AccountRequest(BigDecimal.valueOf(500));
        MvcResult accountResult = mockMvc.perform(post("/api/accounts")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(accountReq)))
                .andReturn();

        accountNumber = objectMapper.readTree(accountResult.getResponse().getContentAsString())
                .get("accountNumber").asText();
    }

    @Test
    void deposit_Success() throws Exception {
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(500), null);

        mockMvc.perform(post("/api/transactions/deposit")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("DEPOSIT"))
                .andExpect(jsonPath("$.amount").value(500));
    }

    @Test
    void deposit_Fails_WhenNoToken() throws Exception {
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(500), null);

        mockMvc.perform(post("/api/transactions/deposit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.statusCode").value(401));
    }

    @Test
    void withdraw_Success() throws Exception {
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), null);

        mockMvc.perform(post("/api/transactions/withdraw")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("WITHDRAW"))
                .andExpect(jsonPath("$.amount").value(200));
    }

    @Test
    void withdraw_Fails_WhenInsufficientFunds() throws Exception {
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(99999), null);

        mockMvc.perform(post("/api/transactions/withdraw")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.statusCode").value(400))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("Insufficient funds")));
    }

    @Test
    void transfer_Success() throws Exception {
        RegisterRequest register2 = new RegisterRequest("user2", "user2@test.com", "password123");
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(register2)));

        LoginRequest login2 = new LoginRequest("user2@test.com", "password123");
        MvcResult login2Result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(login2)))
                .andReturn();
        String token2 = objectMapper.readTree(login2Result.getResponse().getContentAsString())
                .get("token").asText();

        AccountRequest accountReq2 = new AccountRequest(BigDecimal.valueOf(500));
        MvcResult account2Result = mockMvc.perform(post("/api/accounts")
                        .header("Authorization", "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(accountReq2)))
                .andReturn();
        String accountNumber2 = objectMapper.readTree(account2Result.getResponse().getContentAsString())
                .get("accountNumber").asText();

        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), accountNumber2);

        mockMvc.perform(post("/api/transactions/transfer")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.type").value("TRANSFER"))
                .andExpect(jsonPath("$.amount").value(200));
    }

    @Test
    void transfer_Fails_WhenSameAccount() throws Exception {
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), accountNumber);

        mockMvc.perform(post("/api/transactions/transfer")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "key-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.statusCode").value(400));
    }

    @Test
    void history_Success() throws Exception {
        mockMvc.perform(get("/api/transactions/history/" + accountNumber)
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").isArray());
    }

    @Test
    void history_Fails_WhenNoToken() throws Exception {
        mockMvc.perform(get("/api/transactions/history/" + accountNumber))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void transfer_SameKeyTwice_DebitsOnceAndReturnsIdenticalResponse() throws Exception {
        String target = createAccount(token);
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), target);

        MvcResult first = transfer(token, "key-1", req);
        MvcResult second = transfer(token, "key-1", req);

        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getStatus()).isEqualTo(200);
        assertThat(second.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertBalance(accountNumber, "300");
        assertBalance(target, "700");
        mockMvc.perform(get("/api/transactions/history/" + accountNumber)
                        .header("Authorization", "Bearer " + token))
                .andExpect(jsonPath("$.totalElements").value(1));
    }

    @Test
    void transfer_SameKeyDifferentPayload_Returns409() throws Exception {
        String target = createAccount(token);

        transfer(token, "key-1", new TransactionRequest(accountNumber, BigDecimal.valueOf(200), target));
        MvcResult second = transfer(token, "key-1",
                new TransactionRequest(accountNumber, BigDecimal.valueOf(100), target));

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertBalance(accountNumber, "300");
        assertBalance(target, "700");
    }

    @Test
    void transfer_MissingOrBlankKey_Returns400() throws Exception {
        String target = createAccount(token);
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), target);

        mockMvc.perform(post("/api/transactions/transfer")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.statusCode").value(400));

        assertThat(transfer(token, "   ", req).getResponse().getStatus()).isEqualTo(400);
        assertBalance(accountNumber, "500");
    }

    @Test
    void transfer_FailedAttempt_DoesNotBurnTheKey() throws Exception {
        String target = createAccount(token);
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(800), target);

        assertThat(transfer(token, "key-1", req).getResponse().getStatus()).isEqualTo(400);

        mockMvc.perform(post("/api/transactions/deposit")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "top-up-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransactionRequest(accountNumber, BigDecimal.valueOf(500), null))))
                .andExpect(status().isOk());

        assertThat(transfer(token, "key-1", req).getResponse().getStatus()).isEqualTo(200);
        assertBalance(accountNumber, "200");
        assertBalance(target, "1300");
    }

    @Test
    void transfer_SameKeyFromAnotherUser_IsIndependent() throws Exception {
        String otherToken = registerAndLogin("user2", "user2@test.com");
        String otherAccount = createAccount(otherToken);

        MvcResult mine = transfer(token, "key-1",
                new TransactionRequest(accountNumber, BigDecimal.valueOf(200), otherAccount));
        MvcResult theirs = transfer(otherToken, "key-1",
                new TransactionRequest(otherAccount, BigDecimal.valueOf(100), accountNumber));

        assertThat(mine.getResponse().getStatus()).isEqualTo(200);
        assertThat(theirs.getResponse().getStatus()).isEqualTo(200);
        assertBalance(accountNumber, "400");
    }

    @Test
    void transfer_ConcurrentRequestsWithSameKey_DebitOnlyOnce() throws Exception {
        String target = createAccount(token);
        TransactionRequest req = new TransactionRequest(accountNumber, BigDecimal.valueOf(200), target);
        CountDownLatch start = new CountDownLatch(1);
        Callable<Integer> call = () -> {
            start.await();
            return transfer(token, "key-1", req).getResponse().getStatus();
        };

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> first = pool.submit(call);
            Future<Integer> second = pool.submit(call);
            start.countDown();

            List<Integer> statuses = List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));

            assertThat(statuses).contains(200).allMatch(s -> s == 200 || s == 409);
        } finally {
            pool.shutdownNow();
        }
        assertBalance(accountNumber, "300");
        assertBalance(target, "700");
    }


    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw", "transfer"})
    void operation_RejectsInvalidAmountPrecision_WithoutSideEffects(String operation) throws Exception {
        String target = createAccount(token);

        for (String amount : List.of("0.001", "0.005", "1.999", "100.500", "100000000000000000")) {
            MvcResult result = postAmount(operation, "key-1", target, amount);

            assertThat(result.getResponse().getStatus()).as(amount).isEqualTo(400);
            JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
            assertThat(body.get("statusCode").asInt()).isEqualTo(400);
            assertThat(body.get("message").asText())
                    .startsWith("Validation Failed -> amount:")
                    .contains("2 decimal places");
        }

        assertBalance(accountNumber, "500");
        assertBalance(target, "500");
        assertThat(transactionRepository.count()).isZero();
        assertThat(idempotencyKeyRepository.count()).isZero();
    }

    @Test
    void amountsWithUpToTwoDecimals_AreAcceptedAndStoredExactly() throws Exception {
        String target = createAccount(token);

        assertThat(postAmount("deposit", "key-1", target, "100.50").getResponse().getStatus()).isEqualTo(200);
        assertThat(postAmount("withdraw", "key-2", target, "0.01").getResponse().getStatus()).isEqualTo(200);
        assertThat(postAmount("transfer", "key-3", target, "25.25").getResponse().getStatus()).isEqualTo(200);

        assertBalance(accountNumber, "575.24");
        assertBalance(target, "525.25");
    }

    @Test
    void transfer_RejectedAmount_DoesNotBurnTheKey() throws Exception {
        String target = createAccount(token);

        assertThat(postAmount("transfer", "key-1", target, "0.005").getResponse().getStatus()).isEqualTo(400);
        assertThat(postAmount("transfer", "key-1", target, "0.01").getResponse().getStatus()).isEqualTo(200);

        assertBalance(accountNumber, "499.99");
        assertBalance(target, "500.01");
    }

    @Test
    void transfer_RetryWithDifferentTrailingZeros_ReplaysOriginalResponse() throws Exception {
        String target = createAccount(token);

        MvcResult first = postAmount("transfer", "key-1", target, "200");
        MvcResult retry = postAmount("transfer", "key-1", target, "200.00");

        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertBalance(accountNumber, "300");
        assertBalance(target, "700");
    }


    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw"})
    void operation_SameKeyTwice_AppliesOnceAndReturnsIdenticalResponse(String operation) throws Exception {
        MvcResult first = postOperation(operation, "key-1", "200");
        MvcResult retry = postOperation(operation, "key-1", "200.00");

        assertThat(first.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertBalance(accountNumber, operation.equals("deposit") ? "700" : "300");
        assertThat(transactionRepository.count()).isEqualTo(1);
        assertThat(idempotencyKeyRepository.count()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw"})
    void operation_SameKeyDifferentAmount_Returns409(String operation) throws Exception {
        postOperation(operation, "key-1", "200");
        MvcResult second = postOperation(operation, "key-1", "100");

        assertThat(second.getResponse().getStatus()).isEqualTo(409);
        assertBalance(accountNumber, operation.equals("deposit") ? "700" : "300");
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw"})
    void operation_MissingBlankOrTooLongKey_Returns400(String operation) throws Exception {
        mockMvc.perform(post("/api/transactions/" + operation)
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(
                                new TransactionRequest(accountNumber, BigDecimal.valueOf(200), null))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Idempotency-Key header is required"));

        assertThat(postOperation(operation, "   ", "200").getResponse().getStatus()).isEqualTo(400);
        assertThat(postOperation(operation, "a".repeat(256), "200").getResponse().getStatus()).isEqualTo(400);
        assertBalance(accountNumber, "500");
        assertThat(transactionRepository.count()).isZero();
        assertThat(idempotencyKeyRepository.count()).isZero();
    }

    @Test
    void sameKeyAcrossOperations_Returns409() throws Exception {
        String target = createAccount(token);

        assertThat(postAmount("deposit", "key-1", target, "100").getResponse().getStatus()).isEqualTo(200);
        assertThat(postAmount("withdraw", "key-1", target, "100").getResponse().getStatus()).isEqualTo(409);
        assertThat(postAmount("transfer", "key-1", target, "100").getResponse().getStatus()).isEqualTo(409);

        assertBalance(accountNumber, "600");
        assertBalance(target, "500");
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void withdraw_RetryAfterBalanceIsDrained_ReplaysOriginalResponse() throws Exception {
        MvcResult first = postOperation("withdraw", "key-1", "500");
        MvcResult retry = postOperation("withdraw", "key-1", "500");

        assertThat(retry.getResponse().getStatus()).isEqualTo(200);
        assertThat(retry.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());
        assertBalance(accountNumber, "0");
    }

    @Test
    void withdraw_FailedAttempt_DoesNotBurnTheKey() throws Exception {
        assertThat(postOperation("withdraw", "key-1", "800").getResponse().getStatus()).isEqualTo(400);
        assertThat(idempotencyKeyRepository.count()).isZero();

        assertThat(postOperation("deposit", "top-up-1", "500").getResponse().getStatus()).isEqualTo(200);
        assertThat(postOperation("withdraw", "key-1", "800").getResponse().getStatus()).isEqualTo(200);

        assertBalance(accountNumber, "200");
    }

    @ParameterizedTest
    @ValueSource(strings = {"deposit", "withdraw"})
    void operation_ConcurrentRequestsWithSameKey_AppliedOnlyOnce(String operation) throws Exception {
        List<Integer> statuses = runConcurrently(
                () -> postOperation(operation, "key-1", "200").getResponse().getStatus(),
                () -> postOperation(operation, "key-1", "200").getResponse().getStatus());

        assertThat(statuses).contains(200).allMatch(s -> s == 200 || s == 409);
        assertBalance(accountNumber, operation.equals("deposit") ? "700" : "300");
        assertThat(transactionRepository.count()).isEqualTo(1);
    }

    @Test
    void concurrentDepositAndWithdrawWithSameKey_OnlyOneSucceeds() throws Exception {
        List<Integer> statuses = runConcurrently(
                () -> postOperation("deposit", "key-1", "200").getResponse().getStatus(),
                () -> postOperation("withdraw", "key-1", "200").getResponse().getStatus());

        assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        assertThat(transactionRepository.count()).isEqualTo(1);
    }


    private List<Integer> runConcurrently(Callable<Integer> first, Callable<Integer> second) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> firstStatus = pool.submit(() -> {
                start.await();
                return first.call();
            });
            Future<Integer> secondStatus = pool.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return List.of(firstStatus.get(20, TimeUnit.SECONDS), secondStatus.get(20, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private MvcResult postOperation(String operation, String key, String amount) throws Exception {
        String body = """
                {"accountNumber":"%s","amount":%s}
                """.formatted(accountNumber, amount);
        return mockMvc.perform(post("/api/transactions/" + operation)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private MvcResult postAmount(String operation, String key, String target, String amount) throws Exception {
        String body = """
                {"accountNumber":"%s","targetAccountNumber":"%s","amount":%s}
                """.formatted(accountNumber, target, amount);
        return mockMvc.perform(post("/api/transactions/" + operation)
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn();
    }

    private MvcResult transfer(String authToken, String key, TransactionRequest req) throws Exception {
        return mockMvc.perform(post("/api/transactions/transfer")
                        .header("Authorization", "Bearer " + authToken)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andReturn();
    }

    private String registerAndLogin(String username, String email) throws Exception {
        mockMvc.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new RegisterRequest(username, email, "password123"))));

        MvcResult result = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new LoginRequest(email, "password123"))))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private String createAccount(String authToken) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/accounts")
                        .header("Authorization", "Bearer " + authToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(new AccountRequest(BigDecimal.valueOf(500)))))
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accountNumber").asText();
    }

    private void assertBalance(String number, String expected) throws Exception {
        assertThat(accountRepository.findByAccountNumber(number).orElseThrow().getBalance())
                .isEqualByComparingTo(expected);
    }
}

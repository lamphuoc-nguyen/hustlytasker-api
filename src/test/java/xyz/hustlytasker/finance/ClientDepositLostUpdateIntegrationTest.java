package xyz.hustlytasker.finance;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import xyz.hustlytasker.client.entity.Client;
import xyz.hustlytasker.client.repository.ClientRepository;
import xyz.hustlytasker.client.service.ClientBillingService;
import xyz.hustlytasker.support.AbstractIntegrationTest;
import xyz.hustlytasker.tenant.entity.Profile;
import xyz.hustlytasker.tenant.repository.ProfileRepository;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * N78 (đợt rà SQL 2026-10-29) — lost update trên {@code Client.depositBalance}. Một transaction nạp
 * {@code Client} để sửa field khác (tên, đánh giá thanh toán…) rồi {@code save}; Hibernate sinh câu UPDATE
 * ghi lại MỌI cột, kể cả số dư cọc đọc từ lúc nạp. Nếu giữa lúc nạp và lúc commit có một lượt
 * {@link ClientBillingService} trừ/hoàn cọc, số dư bị ghi đè về giá trị cũ. {@code FOR UPDATE} của
 * {@code deductForInvoice} không cứu được vì transaction sửa client không khoá dòng.
 *
 * <p>Hai transaction chạy trên cùng một luồng: T2 mở bằng {@code REQUIRES_NEW} (connection riêng) và commit
 * trong lúc T1 đang treo, nên thứ tự là tất định, không cần barrier.
 */
class ClientDepositLostUpdateIntegrationTest extends AbstractIntegrationTest {

    @Autowired private ProfileRepository profileRepository;
    @Autowired private ClientRepository clientRepository;
    @Autowired private ClientBillingService clientBillingService;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private JdbcTemplate jdbc;

    private Integer seedClient(BigDecimal deposit) {
        Profile profile = profileRepository.save(Profile.builder().name("N78Profile_" + UUID.randomUUID()).build());
        return jdbc.queryForObject(
                "INSERT INTO \"Client\" (name, \"profileId\", status, \"depositBalance\", \"updatedAt\") "
                        + "VALUES (?, ?, 'ACTIVE', ?, now()) RETURNING id",
                Integer.class, "N78Client_" + UUID.randomUUID(), profile.getId(), deposit);
    }

    private BigDecimal depositOf(Integer clientId) {
        return jdbc.queryForObject("SELECT \"depositBalance\" FROM \"Client\" WHERE id = ?", BigDecimal.class, clientId);
    }

    @Test
    void renameDuringConcurrentDeduction_keepsTheDeductedBalance() {
        Integer clientId = seedClient(BigDecimal.valueOf(1000));
        TransactionTemplate t1 = new TransactionTemplate(transactionManager);
        TransactionTemplate t2 = new TransactionTemplate(transactionManager);
        t2.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        t1.executeWithoutResult(s -> {
            Client client = clientRepository.findById(clientId).orElseThrow();
            BigDecimal deducted = t2.execute(s2 -> clientBillingService.deductForInvoice(clientId, BigDecimal.valueOf(600)));
            assertEquals(0, BigDecimal.valueOf(600).compareTo(deducted));
            client.setName("N78Renamed_" + UUID.randomUUID());
            clientRepository.save(client);
        });

        assertEquals(0, BigDecimal.valueOf(400).compareTo(depositOf(clientId)),
                "lượt sửa tên không được ghi đè số dư cọc đã trừ (1000 - 600 = 400)");
    }

    @Test
    void ratingEditDuringConcurrentRefund_keepsTheRefundedBalance() {
        Integer clientId = seedClient(BigDecimal.valueOf(100));
        TransactionTemplate t1 = new TransactionTemplate(transactionManager);
        TransactionTemplate t2 = new TransactionTemplate(transactionManager);
        t2.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        t1.executeWithoutResult(s -> {
            Client client = clientRepository.findById(clientId).orElseThrow();
            t2.executeWithoutResult(s2 -> clientBillingService.refund(clientId, BigDecimal.valueOf(250)));
            client.setPaymentRating(5);
            clientRepository.save(client);
        });

        assertEquals(0, BigDecimal.valueOf(350).compareTo(depositOf(clientId)),
                "lượt sửa đánh giá không được ghi đè khoản hoàn cọc (100 + 250 = 350)");
        assertEquals(5, jdbc.queryForObject("SELECT \"paymentRating\" FROM \"Client\" WHERE id = ?", Integer.class, clientId));
    }
}

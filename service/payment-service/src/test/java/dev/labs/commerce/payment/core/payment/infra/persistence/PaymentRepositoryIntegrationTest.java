package dev.labs.commerce.payment.core.payment.infra.persistence;

import dev.labs.commerce.payment.core.payment.domain.Payment;
import dev.labs.commerce.payment.core.payment.domain.PaymentRepository;
import dev.labs.commerce.payment.core.payment.domain.PgProvider;
import dev.labs.commerce.payment.support.AbstractIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentRepositoryIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private PaymentRepository paymentRepository;

    @Test
    @DisplayName("같은 orderId로 결제를 두 번 저장하면 유니크 제약 위반이 발생한다")
    void save_duplicateOrderId_throwsDataIntegrityViolation() {
        // given
        final String orderId = UUID.randomUUID().toString();
        paymentRepository.saveAndFlush(newPayment(orderId, UUID.randomUUID().toString()));
        final Payment duplicate = newPayment(orderId, UUID.randomUUID().toString());

        // when & then
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("같은 idempotencyKey로 결제를 두 번 저장하면 유니크 제약 위반이 발생한다")
    void save_duplicateIdempotencyKey_throwsDataIntegrityViolation() {
        // given
        final String idempotencyKey = UUID.randomUUID().toString();
        paymentRepository.saveAndFlush(newPayment(UUID.randomUUID().toString(), idempotencyKey));
        final Payment duplicate = newPayment(UUID.randomUUID().toString(), idempotencyKey);

        // when & then
        assertThatThrownBy(() -> paymentRepository.saveAndFlush(duplicate))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private Payment newPayment(String orderId, String idempotencyKey) {
        return Payment.create(orderId, 1L, 10_000L, "KRW", idempotencyKey,
                PgProvider.MOCK_PAY, Instant.now());
    }
}

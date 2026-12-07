package dev.labs.commerce.payment.api.http;

import dev.labs.commerce.common.error.DependencyTimeoutException;
import dev.labs.commerce.common.error.DependencyUnavailableException;
import dev.labs.commerce.payment.core.payment.application.usecase.GetPaymentByOrderUseCase;
import dev.labs.commerce.payment.core.payment.application.usecase.GetPaymentUseCase;
import dev.labs.commerce.payment.core.payment.application.usecase.InitializePaymentUseCase;
import dev.labs.commerce.payment.core.payment.application.usecase.dto.InitializePaymentCommand;
import dev.labs.commerce.payment.core.payment.domain.OrderStatus;
import dev.labs.commerce.payment.core.payment.domain.exception.OrderNotFoundException;
import dev.labs.commerce.payment.core.payment.domain.exception.OrderNotPayableException;
import dev.labs.commerce.payment.core.payment.domain.exception.PaymentAlreadyExistsException;
import dev.labs.commerce.payment.core.payment.domain.exception.PaymentErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import static org.hamcrest.Matchers.blankOrNullString;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PaymentRestController.class)
class PaymentRestControllerTest {

    private static final String PATH = "/api/v1/payments";
    private static final String VALID_BODY = """
                {
                  "orderId": "order-1",
                  "customerId": 1,
                  "amount": 20000,
                  "currency": "KRW",
                  "idempotencyKey": "idem-1"
                }
                """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private InitializePaymentUseCase initializePaymentUseCase;

    @MockitoBean
    private GetPaymentUseCase getPaymentUseCase;

    @MockitoBean
    private GetPaymentByOrderUseCase getPaymentByOrderUseCase;

    @Test
    @DisplayName("요청 필드 검증 실패는 400 VALIDATION_ERROR와 필드별 errors로 응답한다")
    void initializePayment_invalidRequest_returns400() throws Exception {
        // given
        final String body = """
                {
                  "orderId": " ",
                  "customerId": 0,
                  "amount": -1,
                  "currency": "",
                  "idempotencyKey": null
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("orderId", "customerId", "amount", "currency", "idempotencyKey")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(initializePaymentUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("주문이 없으면 404로 응답한다")
    void initializePayment_orderNotFound_returns404() throws Exception {
        // given
        given(initializePaymentUseCase.execute(any(InitializePaymentCommand.class))).willThrow(new OrderNotFoundException("order-1"));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND");
    }

    @Test
    @DisplayName("이미 결제가 존재하면 409로 응답한다")
    void initializePayment_alreadyExists_returns409() throws Exception {
        // given
        given(initializePaymentUseCase.execute(any(InitializePaymentCommand.class))).willThrow(new PaymentAlreadyExistsException());

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.CONFLICT, "PAYMENT_ALREADY_EXISTS");
    }

    @Test
    @DisplayName("결제 가능한 주문 상태가 아니면 409로 응답한다")
    void initializePayment_orderNotPayable_returns409() throws Exception {
        // given
        given(initializePaymentUseCase.execute(any(InitializePaymentCommand.class))).willThrow(new OrderNotPayableException("order-1", OrderStatus.PAID));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.CONFLICT, "ORDER_NOT_PAYABLE");
    }

    @Test
    @DisplayName("주문 서비스를 사용할 수 없으면 503으로 응답한다")
    void initializePayment_orderServiceUnavailable_returns503() throws Exception {
        // given
        given(initializePaymentUseCase.execute(any(InitializePaymentCommand.class))).willThrow(new DependencyUnavailableException(PaymentErrorCode.ORDER_SERVICE_UNAVAILABLE));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.SERVICE_UNAVAILABLE, "ORDER_SERVICE_UNAVAILABLE");
    }

    @Test
    @DisplayName("재고 서비스 호출이 타임아웃되면 504로 응답한다")
    void initializePayment_inventoryServiceTimeout_returns504() throws Exception {
        // given
        given(initializePaymentUseCase.execute(any(InitializePaymentCommand.class))).willThrow(new DependencyTimeoutException(PaymentErrorCode.INVENTORY_SERVICE_TIMEOUT));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.GATEWAY_TIMEOUT, "INVENTORY_SERVICE_TIMEOUT");
    }

    private ResultActions perform(final String body) throws Exception {
        return mockMvc.perform(post(PATH)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private ResultActions expectProblemDetail(final ResultActions result,
                                              final HttpStatus status,
                                              final String code) throws Exception {
        return result
                .andExpect(status().is(status.value()))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value(status.getReasonPhrase()))
                .andExpect(jsonPath("$.status").value(status.value()))
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.instance").value(PATH))
                .andExpect(jsonPath("$.code").value(code));
    }
}

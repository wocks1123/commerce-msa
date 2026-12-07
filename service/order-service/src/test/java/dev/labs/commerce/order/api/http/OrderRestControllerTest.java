package dev.labs.commerce.order.api.http;

import dev.labs.commerce.common.error.DependencyTimeoutException;
import dev.labs.commerce.common.error.DependencyUnavailableException;
import dev.labs.commerce.order.core.order.application.usecase.CreateOrderUseCase;
import dev.labs.commerce.order.core.order.application.usecase.GetSalesOrderUseCase;
import dev.labs.commerce.order.core.order.application.usecase.dto.CreateOrderCommand;
import dev.labs.commerce.order.core.order.domain.error.OrderErrorCode;
import dev.labs.commerce.order.core.order.domain.error.OrderProductInvalidException;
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

@WebMvcTest(OrderRestController.class)
class OrderRestControllerTest {

    private static final String PATH = "/api/v1/orders";
    private static final String VALID_BODY = """
                {
                  "customerId": 1,
                  "currency": "KRW",
                  "totalPrice": 20000,
                  "totalAmount": 2,
                  "items": [
                    { "productId": 1, "unitPrice": 10000, "quantity": 2, "lineAmount": 20000, "currency": "KRW" }
                  ]
                }
                """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private CreateOrderUseCase createOrderUseCase;

    @MockitoBean
    private GetSalesOrderUseCase getSalesOrderUseCase;

    @Test
    @DisplayName("요청 필드 검증 실패는 400 VALIDATION_ERROR와 필드별 errors로 응답한다")
    void createOrder_invalidRequest_returns400() throws Exception {
        // given
        final String body = """
                {
                  "customerId": 0,
                  "currency": " ",
                  "totalPrice": -1,
                  "totalAmount": 0,
                  "items": []
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("customerId", "currency", "totalPrice", "totalAmount", "items")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(createOrderUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("주문 항목 내부 필드 검증 실패는 인덱스가 포함된 필드 경로로 응답한다")
    void createOrder_invalidItem_returns400WithNestedField() throws Exception {
        // given
        final String body = """
                {
                  "customerId": 1,
                  "currency": "KRW",
                  "totalPrice": 20000,
                  "totalAmount": 2,
                  "items": [
                    { "productId": 0, "unitPrice": 10000, "quantity": 0, "lineAmount": 20000, "currency": "KRW" }
                  ]
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("items[0].productId", "items[0].quantity")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(createOrderUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("주문 불가 상품이면 400과 해당 ErrorCode로 응답한다")
    void createOrder_productNotActive_returns400() throws Exception {
        // given
        given(createOrderUseCase.execute(any(CreateOrderCommand.class))).willThrow(new OrderProductInvalidException(OrderErrorCode.PRODUCT_NOT_ACTIVE, "productId=1"));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "PRODUCT_NOT_ACTIVE");
    }

    @Test
    @DisplayName("상품 서비스를 사용할 수 없으면 503으로 응답한다")
    void createOrder_productServiceUnavailable_returns503() throws Exception {
        // given
        given(createOrderUseCase.execute(any(CreateOrderCommand.class))).willThrow(new DependencyUnavailableException(OrderErrorCode.PRODUCT_SERVICE_UNAVAILABLE));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.SERVICE_UNAVAILABLE, "PRODUCT_SERVICE_UNAVAILABLE");
    }

    @Test
    @DisplayName("상품 서비스 호출이 타임아웃되면 504로 응답한다")
    void createOrder_productServiceTimeout_returns504() throws Exception {
        // given
        given(createOrderUseCase.execute(any(CreateOrderCommand.class))).willThrow(new DependencyTimeoutException(OrderErrorCode.PRODUCT_SERVICE_TIMEOUT));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.GATEWAY_TIMEOUT, "PRODUCT_SERVICE_TIMEOUT");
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

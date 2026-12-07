package dev.labs.commerce.inventory.api.http;

import dev.labs.commerce.inventory.core.inventory.application.usecase.GetInventoryUseCase;
import dev.labs.commerce.inventory.core.inventory.application.usecase.IncreaseInventoryQuantityUseCase;
import dev.labs.commerce.inventory.core.inventory.application.usecase.ReserveOrderInventoryUseCase;
import dev.labs.commerce.inventory.core.inventory.application.usecase.dto.ReserveOrderInventoryCommand;
import dev.labs.commerce.inventory.core.inventory.domain.error.InsufficientStockException;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryNotFoundException;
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

@WebMvcTest(InventoryRestController.class)
class InventoryRestControllerTest {

    private static final String PATH = "/api/v1/inventories/reserve";
    private static final String VALID_BODY = """
                {
                  "orderId": "order-1",
                  "items": [ { "productId": 1, "quantity": 2 } ]
                }
                """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private GetInventoryUseCase getInventoryUseCase;

    @MockitoBean
    private IncreaseInventoryQuantityUseCase increaseInventoryQuantityUseCase;

    @MockitoBean
    private ReserveOrderInventoryUseCase reserveOrderInventoryUseCase;

    @Test
    @DisplayName("요청 필드 검증 실패는 400 VALIDATION_ERROR와 필드별 errors로 응답한다")
    void reserveOrderInventory_invalidRequest_returns400() throws Exception {
        // given
        final String body = """
                {
                  "orderId": " ",
                  "items": []
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("orderId", "items")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(reserveOrderInventoryUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("예약 항목 내부 필드 검증 실패는 인덱스가 포함된 필드 경로로 응답한다")
    void reserveOrderInventory_invalidItem_returns400WithNestedField() throws Exception {
        // given
        final String body = """
                {
                  "orderId": "order-1",
                  "items": [ { "productId": null, "quantity": 0 } ]
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder("items[0].productId", "items[0].quantity")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(reserveOrderInventoryUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("동일 상품이 중복 포함되면 UseCase를 호출하지 않고 400 DUPLICATE_PRODUCT_IN_REQUEST로 응답한다")
    void reserveOrderInventory_duplicateProduct_returns400() throws Exception {
        // given
        final String body = """
                {
                  "orderId": "order-1",
                  "items": [ { "productId": 1, "quantity": 1 }, { "productId": 1, "quantity": 2 } ]
                }
                """;

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "DUPLICATE_PRODUCT_IN_REQUEST")
                .andExpect(jsonPath("$.errors").doesNotExist());
        then(reserveOrderInventoryUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("재고 정보가 없으면 404로 응답한다")
    void reserveOrderInventory_inventoryNotFound_returns404() throws Exception {
        // given
        given(reserveOrderInventoryUseCase.execute(any(ReserveOrderInventoryCommand.class))).willThrow(new InventoryNotFoundException(InventoryErrorCode.INVENTORY_NOT_FOUND));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.NOT_FOUND, "INVENTORY_NOT_FOUND");
    }

    @Test
    @DisplayName("재고가 부족하면 409로 응답한다")
    void reserveOrderInventory_insufficientStock_returns409() throws Exception {
        // given
        given(reserveOrderInventoryUseCase.execute(any(ReserveOrderInventoryCommand.class))).willThrow(new InsufficientStockException(InventoryErrorCode.INSUFFICIENT_STOCK));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.CONFLICT, "INSUFFICIENT_STOCK");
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

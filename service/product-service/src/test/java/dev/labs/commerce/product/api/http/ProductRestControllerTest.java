package dev.labs.commerce.product.api.http;

import dev.labs.commerce.product.core.product.application.usecase.ChangeProductStatusUseCase;
import dev.labs.commerce.product.core.product.application.usecase.GetProductUseCase;
import dev.labs.commerce.product.core.product.application.usecase.ListProductsByIdsUseCase;
import dev.labs.commerce.product.core.product.application.usecase.ListProductsUseCase;
import dev.labs.commerce.product.core.product.application.usecase.ModifyProductUseCase;
import dev.labs.commerce.product.core.product.application.usecase.RegisterProductUseCase;
import dev.labs.commerce.product.core.product.application.usecase.dto.RegisterProductCommand;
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

@WebMvcTest(ProductRestController.class)
class ProductRestControllerTest {

    private static final String PATH = "/api/v1/products";
    private static final String VALID_BODY = """
                {
                  "productName": "피규어",
                  "listPrice": 10000,
                  "sellingPrice": 9000,
                  "currency": "KRW",
                  "category": "FIGURE"
                }
                """;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private RegisterProductUseCase registerProductUseCase;

    @MockitoBean
    private ModifyProductUseCase modifyProductUseCase;

    @MockitoBean
    private ChangeProductStatusUseCase changeProductStatusUseCase;

    @MockitoBean
    private GetProductUseCase getProductUseCase;

    @MockitoBean
    private ListProductsUseCase listProductsUseCase;

    @MockitoBean
    private ListProductsByIdsUseCase listProductsByIdsUseCase;

    @Test
    @DisplayName("필수값 누락, 음수 가격은 400 VALIDATION_ERROR와 필드별 errors로 응답한다")
    void registerProduct_invalidRequest_returns400() throws Exception {
        // given
        final String body = """
                {
                  "productName": " ",
                  "listPrice": -1,
                  "sellingPrice": null,
                  "currency": "",
                  "category": null,
                  "thumbnailUrl": "%s"
                }
                """.formatted("a".repeat(501));

        // when
        final ResultActions result = perform(body);

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.errors[*].field", containsInAnyOrder(
                        "productName", "listPrice", "sellingPrice", "currency", "category", "thumbnailUrl")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
        then(registerProductUseCase).should(never()).execute(any());
    }

    @Test
    @DisplayName("처리되지 않은 예외는 500 INTERNAL_ERROR로 응답한다")
    void registerProduct_unhandledException_returns500() throws Exception {
        // given
        given(registerProductUseCase.execute(any(RegisterProductCommand.class))).willThrow(new IllegalStateException("boom"));

        // when
        final ResultActions result = perform(VALID_BODY);

        // then
        expectProblemDetail(result, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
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

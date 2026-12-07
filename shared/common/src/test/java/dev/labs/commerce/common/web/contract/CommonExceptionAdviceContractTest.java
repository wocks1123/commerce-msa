package dev.labs.commerce.common.web.contract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.stream.Stream;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.blankOrNullString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ErrorContractTestController.class)
class CommonExceptionAdviceContractTest {

    @Autowired
    private MockMvc mockMvc;

    static Stream<Arguments> exceptionMappings() {
        return Stream.of(
                Arguments.of("VALIDATION", HttpStatus.BAD_REQUEST, "TEST_VALIDATION"),
                Arguments.of("NOT_FOUND", HttpStatus.NOT_FOUND, "TEST_NOT_FOUND"),
                Arguments.of("CONFLICT", HttpStatus.CONFLICT, "TEST_CONFLICT"),
                Arguments.of("DEPENDENCY_UNAVAILABLE", HttpStatus.SERVICE_UNAVAILABLE, "TEST_DEPENDENCY_UNAVAILABLE"),
                Arguments.of("DEPENDENCY_TIMEOUT", HttpStatus.GATEWAY_TIMEOUT, "TEST_DEPENDENCY_TIMEOUT"),
                Arguments.of("DEPENDENCY", HttpStatus.SERVICE_UNAVAILABLE, "TEST_DEPENDENCY"),
                Arguments.of("CORE", HttpStatus.BAD_REQUEST, "TEST_CORE")
        );
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @MethodSource("exceptionMappings")
    @DisplayName("CoreException 계열 예외는 타입별 HTTP 상태와 ErrorCode를 담은 ProblemDetail로 응답한다")
    void coreException_mapsToStatusAndCode(final String type, final HttpStatus status, final String code) throws Exception {
        // given
        final String path = "/test/exceptions/" + type;

        // when
        final ResultActions result = mockMvc.perform(get(path));

        // then
        expectProblemDetail(result, status, path, code)
                .andExpect(jsonPath("$.detail").isNotEmpty())
                .andExpect(jsonPath("$.errors").doesNotExist());
    }

    @Test
    @DisplayName("처리되지 않은 예외는 500과 INTERNAL_ERROR로 응답하고 내부 메시지를 노출하지 않는다")
    void unhandledException_returns500WithoutInternalMessage() throws Exception {
        // given
        final String path = "/test/exceptions/UNHANDLED";

        // when
        final ResultActions result = mockMvc.perform(get(path));

        // then
        expectProblemDetail(result, HttpStatus.INTERNAL_SERVER_ERROR, path, "INTERNAL_ERROR")
                .andExpect(jsonPath("$.detail").value("An unexpected server error occurred."));
    }

    @Test
    @DisplayName("Bean Validation 위반은 400, VALIDATION_ERROR와 필드별 errors 배열로 응답한다")
    void beanValidationFailure_returns400WithFieldErrors() throws Exception {
        // given
        final String path = "/test/validation";
        final String body = """
                {
                  "name": " ",
                  "quantity": 0,
                  "items": [ { "productId": null } ]
                }
                """;

        // when
        final ResultActions result = mockMvc.perform(post(path)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));

        // then
        expectProblemDetail(result, HttpStatus.BAD_REQUEST, path, "VALIDATION_ERROR")
                .andExpect(jsonPath("$.detail").value("Invalid request parameters."))
                .andExpect(jsonPath("$.errors", hasSize(3)))
                .andExpect(jsonPath("$.errors[*].field",
                        containsInAnyOrder("name", "quantity", "items[0].productId")))
                .andExpect(jsonPath("$.errors[*].reason", everyItem(not(blankOrNullString()))));
    }

    private ResultActions expectProblemDetail(final ResultActions result,
                                              final HttpStatus status,
                                              final String path,
                                              final String code) throws Exception {
        return result
                .andExpect(status().is(status.value()))
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value(status.getReasonPhrase()))
                .andExpect(jsonPath("$.status").value(status.value()))
                .andExpect(jsonPath("$.detail").exists())
                .andExpect(jsonPath("$.instance").value(path))
                .andExpect(jsonPath("$.code").value(code));
    }
}

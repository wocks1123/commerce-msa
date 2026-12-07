package dev.labs.commerce.common.web.contract;

import dev.labs.commerce.common.error.ConflictException;
import dev.labs.commerce.common.error.CoreException;
import dev.labs.commerce.common.error.DependencyException;
import dev.labs.commerce.common.error.DependencyTimeoutException;
import dev.labs.commerce.common.error.DependencyUnavailableException;
import dev.labs.commerce.common.error.ErrorCode;
import dev.labs.commerce.common.error.NotFoundException;
import dev.labs.commerce.common.error.ValidationException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/test")
public class ErrorContractTestController {

    @PostMapping("/validation")
    public void validate(@RequestBody @Valid ValidationTestRequest request) {
    }

    @GetMapping("/exceptions/{type}")
    public void throwException(@PathVariable ExceptionType type) {
        throw switch (type) {
            case VALIDATION -> new ValidationException(TestErrorCode.TEST_VALIDATION);
            case NOT_FOUND -> new NotFoundException(TestErrorCode.TEST_NOT_FOUND);
            case CONFLICT -> new ConflictException(TestErrorCode.TEST_CONFLICT);
            case DEPENDENCY_UNAVAILABLE -> new DependencyUnavailableException(TestErrorCode.TEST_DEPENDENCY_UNAVAILABLE);
            case DEPENDENCY_TIMEOUT -> new DependencyTimeoutException(TestErrorCode.TEST_DEPENDENCY_TIMEOUT);
            case DEPENDENCY -> new DependencyException(TestErrorCode.TEST_DEPENDENCY);
            case CORE -> new CoreException(TestErrorCode.TEST_CORE);
            case UNHANDLED -> new IllegalStateException("internal detail must not be exposed");
        };
    }

    public enum ExceptionType {
        VALIDATION, NOT_FOUND, CONFLICT, DEPENDENCY_UNAVAILABLE, DEPENDENCY_TIMEOUT, DEPENDENCY, CORE, UNHANDLED
    }

    @Getter
    @RequiredArgsConstructor
    public enum TestErrorCode implements ErrorCode {

        TEST_VALIDATION("TEST_VALIDATION", "validation failed."),
        TEST_NOT_FOUND("TEST_NOT_FOUND", "resource not found."),
        TEST_CONFLICT("TEST_CONFLICT", "resource conflict."),
        TEST_DEPENDENCY_UNAVAILABLE("TEST_DEPENDENCY_UNAVAILABLE", "dependency unavailable."),
        TEST_DEPENDENCY_TIMEOUT("TEST_DEPENDENCY_TIMEOUT", "dependency timed out."),
        TEST_DEPENDENCY("TEST_DEPENDENCY", "dependency failed."),
        TEST_CORE("TEST_CORE", "core failure.");

        private final String code;
        private final String message;
    }

    public record ValidationTestRequest(
            @NotBlank String name,
            @Positive int quantity,
            @NotEmpty List<@Valid Item> items
    ) {
        public record Item(
                @NotNull Long productId
        ) {
        }
    }
}

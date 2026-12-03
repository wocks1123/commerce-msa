package dev.labs.commerce.inventory.core.inventory.application.usecase.dto;

import dev.labs.commerce.common.error.ValidationException;
import dev.labs.commerce.inventory.core.inventory.domain.error.InventoryErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConfirmOrderInventoryCommandTest {

    @Test
    @DisplayName("요청에 동일한 productId가 중복으로 포함되면 ValidationException이 발생한다")
    void create_withDuplicateProductId_throwsValidationException() {
        // given
        final List<ConfirmOrderInventoryCommand.Item> items = List.of(
                new ConfirmOrderInventoryCommand.Item(1L, 1),
                new ConfirmOrderInventoryCommand.Item(2L, 1),
                new ConfirmOrderInventoryCommand.Item(1L, 2)
        );

        // when & then
        assertThatThrownBy(() -> new ConfirmOrderInventoryCommand("order-1", items))
                .isInstanceOf(ValidationException.class)
                .extracting("errorCode")
                .isEqualTo(InventoryErrorCode.DUPLICATE_PRODUCT_IN_REQUEST);
    }

    @Test
    @DisplayName("요청의 productId가 모두 다르면 정상 생성된다")
    void create_withDistinctProductIds_succeeds() {
        // given
        final List<ConfirmOrderInventoryCommand.Item> items = List.of(
                new ConfirmOrderInventoryCommand.Item(1L, 1),
                new ConfirmOrderInventoryCommand.Item(2L, 1)
        );

        // when
        final ConfirmOrderInventoryCommand result = new ConfirmOrderInventoryCommand("order-1", items);

        // then
        assertThat(result.items()).isEqualTo(items);
    }
}

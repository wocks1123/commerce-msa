package dev.labs.commerce.inventory.core.inventory.infra.persistence;

import com.querydsl.jpa.impl.JPAQueryFactory;
import dev.labs.commerce.inventory.core.inventory.domain.Inventory;
import dev.labs.commerce.inventory.core.inventory.domain.InventoryCustomRepository;
import dev.labs.commerce.inventory.core.inventory.domain.QInventory;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class InventoryRepositoryImpl implements InventoryCustomRepository {

    private final JPAQueryFactory factory;

    @Override
    public Optional<Inventory> findByIdWithLock(Long productId) {
        return Optional.ofNullable(
                factory.selectFrom(QInventory.inventory)
                        .where(QInventory.inventory.productId.eq(productId))
                        .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                        .fetchOne()
        );
    }

}

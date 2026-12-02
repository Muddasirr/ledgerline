package io.github.muddasirr.ledgerline.ledger;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface LedgerTransactionRepository extends JpaRepository<LedgerTransaction, UUID> {

    Optional<LedgerTransaction> findByClientIdAndIdempotencyKey(String clientId, String idempotencyKey);
}

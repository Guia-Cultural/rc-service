package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.CatalogSyncRun;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface CatalogSyncRunRepository extends JpaRepository<CatalogSyncRun, Long> {

    List<CatalogSyncRun> findTop20ByOrderByIdRunDesc();

    Optional<CatalogSyncRun> findFirstByOrderByIdRunDesc();

    Optional<CatalogSyncRun> findFirstByTriggerSourceOrderByIdRunDesc(String triggerSource);

    Optional<CatalogSyncRun> findFirstByStatusOrderByIdRunDesc(CatalogSyncRun.Status status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<CatalogSyncRun> findForUpdateByIdRun(Long id);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE catalog_sync_runs SET lease_until = :leaseUntil
            WHERE id_run = :id AND status = 'RUNNING' AND (lease_until IS NULL OR lease_until < :now)
            """, nativeQuery = true)
    int acquireLease(Long id, LocalDateTime now, LocalDateTime leaseUntil);

    /** Devolve o lease quando o passo falha por erro inesperado, para o próximo passo não esperar 10 minutos. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = "UPDATE catalog_sync_runs SET lease_until = NULL WHERE id_run = :id AND lease_until = :leaseUntil",
            nativeQuery = true)
    int releaseLease(Long id, LocalDateTime leaseUntil);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            UPDATE catalog_sync_runs SET api_calls = api_calls + 1
            WHERE id_run = :id AND status = 'RUNNING' AND lease_until = :leaseUntil AND api_calls < :limit
            """, nativeQuery = true)
    int countApiCall(Long id, LocalDateTime leaseUntil, int limit);
}

package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.enums.Status;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

@Repository
public interface PlacesRepository extends JpaRepository<Places, Long>, JpaSpecificationExecutor<Places> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Places> findForUpdateByIdLoc(Long idLoc);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<Places> findForUpdateBySourceAndExternalId(String source, String externalId);

    Optional<NearbyPlace> findFirstByWikidataIdOrderByIdLoc(String wikidataId);

    List<NearbyPlace> findByCityAndStateOrderByIdLoc(String city, String state);

    interface NearbyPlace {
        Long getIdLoc();
        String getName();
        BigDecimal getLatitude();
        BigDecimal getLongitude();
    }

    // Duplicatas do OpenStreetMap: mesmo nome e mesma categoria perto um do outro.
    @Query("""
            SELECT p.idLoc AS idLoc, p.name AS name, p.latitude AS latitude, p.longitude AS longitude,
                   c.idCat AS categoryId
            FROM Places p LEFT JOIN p.category c
            WHERE p.city = :city AND p.state = :state
            ORDER BY p.idLoc
            """)
    List<CategorizedPlace> findCategorizedByCityAndState(String city, String state);

    interface CategorizedPlace extends NearbyPlace {
        Long getCategoryId();
    }

    @Override
    @EntityGraph(attributePaths = {"category", "createBy"})
    Page<Places> findAll(Specification<Places> spec, Pageable pageable);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findByStatusOrderByDateCreateDesc(Status status);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findByPendingSubmittedAtIsNotNullOrderByPendingSubmittedAtAsc();

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findByCreateBy_IdUserOrderByDateCreateDesc(Long userId);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findAllByOrderByDateCreateDesc();

    boolean existsByNameIgnoreCaseAndCityIgnoreCase(String name, String city);

    List<Places> findByCategory_IdCat(Long catId);
}

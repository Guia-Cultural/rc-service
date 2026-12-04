package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.Places;
import com.rotacultural.rcservice.entities.enums.Status;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PlacesRepository extends JpaRepository<Places, Long>, JpaSpecificationExecutor<Places> {
    @Override
    @EntityGraph(attributePaths = {"category", "createBy"})
    Page<Places> findAll(Specification<Places> spec, Pageable pageable);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findByStatusOrderByDateCreateDesc(Status status);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findByCreateBy_IdUserOrderByDateCreateDesc(Long userId);

    @EntityGraph(attributePaths = {"category", "createBy"})
    List<Places> findAllByOrderByDateCreateDesc();

    boolean existsByNameIgnoreCaseAndCityIgnoreCase(String name, String city);

    List<Places> findByCategory_IdCat(Long catId);
}

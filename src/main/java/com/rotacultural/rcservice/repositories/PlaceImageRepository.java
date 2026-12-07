package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.PlaceImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

@Repository
public interface PlaceImageRepository extends JpaRepository<PlaceImage, Long> {
    List<PlaceImage> findByPlace_IdLocOrderByCoverDescDateCreateAsc(Long idLoc);

    List<PlaceImage> findByPlace_IdLocOrderByIdImage(Long idLoc);

    List<PlaceImage> findByPlace_IdLocInOrderByCoverDescDateCreateAsc(Collection<Long> placeIds);

    long countByPlace_IdLoc(Long idLoc);

    long countByPlace_IdLocAndPendingFalse(Long idLoc);

    List<PlaceImage> findByPlace_IdLocAndPendingTrue(Long idLoc);

    boolean existsByUrlAndPendingTrue(String url);

    void deleteByPlace_IdLoc(Long idLoc);
}

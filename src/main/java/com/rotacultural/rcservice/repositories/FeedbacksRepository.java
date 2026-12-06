package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.Feedbacks;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface FeedbacksRepository extends JpaRepository<Feedbacks, Long> {
    boolean existsByUser_IdUserAndPlaces_IdLoc(Long userId, Long locId);

    Optional<Feedbacks> findByUser_IdUserAndPlaces_IdLoc(Long userId, Long locId);

    List<Feedbacks> findByPlaces_IdLocOrderByDateCreateDesc(Long locId);

    List<Feedbacks> findByUser_IdUserOrderByDateCreateDescIdFeedDesc(Long userId);

    @Query("select f.places.idLoc, avg(f.assessment), count(f) from Feedbacks f where f.places.idLoc in :placeIds group by f.places.idLoc")
    List<Object[]> findRatingStatsByPlaceIds(@Param("placeIds") Collection<Long> placeIds);

    void deleteByUser_IdUser(Long userId);

    void deleteByPlaces_IdLoc(Long locId);
}

package com.rotacultural.rcservice.repositories;

import com.rotacultural.rcservice.entities.Users;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import com.rotacultural.rcservice.entities.enums.Role;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

@Repository
public interface UsersRepository extends JpaRepository<Users, Long> {

    List<Users> findByCep(String cep);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from Users u where u.role = :role")
    List<Users> findByRoleForUpdate(@Param("role") Role role);

    boolean existsByEmail(String email);

    boolean existsByEmailIgnoreCase(String email);

    boolean existsByEmailAndIdUserNot(String email, Long idUser);

    boolean existsByEmailIgnoreCaseAndIdUserNot(String email, Long idUser);

    Optional<Users> findByEmail(String email);

    Optional<Users> findByEmailIgnoreCase(String email);
}

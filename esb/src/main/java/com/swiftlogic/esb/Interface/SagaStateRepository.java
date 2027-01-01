package com.swiftlogic.esb.Interface;

import com.swiftlogic.esb.Models.SagaState;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public interface SagaStateRepository extends JpaRepository<SagaState, String> {

    Optional<SagaState> findByOrderId(String orderId);

    /** Failed orders that aren't fully undone, are due for another try and aren't being undone right now. */
    @Query("""
            select s.orderId from SagaState s
            where s.failedAt is not null
              and s.status <> com.swiftlogic.esb.Models.SagaStatus.CMS_COMPENSATED
              and (s.nextCompensationAt is null or s.nextCompensationAt <= :now)
              and (s.compensationLockedUntil is null or s.compensationLockedUntil <= :now)
            order by s.failedAt
            """)
    List<String> findOrderIdsDueForCompensation(@Param("now") LocalDateTime now, Pageable limit);
}

package com.swiftlogic.esb.Interface;

import com.swiftlogic.esb.Models.SagaState;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface SagaStateRepository extends JpaRepository<SagaState, String> {

    Optional<SagaState> findByOrderId(String orderId);
}

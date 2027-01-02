package com.swiftlogic.esb.Interface;

import com.swiftlogic.esb.Models.OutboxEntry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface OutboxRepository extends JpaRepository<OutboxEntry, Long> {

    List<OutboxEntry> findTop100ByOrderById();
}

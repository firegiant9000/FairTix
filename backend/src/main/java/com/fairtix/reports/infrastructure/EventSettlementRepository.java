package com.fairtix.reports.infrastructure;

import com.fairtix.reports.domain.EventSettlement;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface EventSettlementRepository extends JpaRepository<EventSettlement, UUID> {
  Optional<EventSettlement> findByEventId(UUID eventId);

  /** Settlements of the events that belong to one organisation, and of no other. */
  @Query("SELECT s FROM EventSettlement s WHERE s.eventId IN "
      + "(SELECT e.id FROM Event e WHERE e.organizationId = :orgId)")
  List<EventSettlement> findAllForOrganization(@Param("orgId") UUID orgId);
}

package com.dirtyduty.app.repository;

import com.dirtyduty.app.entity.Chore;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChoreRepository extends JpaRepository<Chore, UUID> {

  List<Chore> findByHousehold_IdAndArchivedAtIsNullOrderByCreatedAtDesc(UUID householdId);

  List<Chore> findByHousehold_IdOrderByCreatedAtDesc(UUID householdId);

  long countByHousehold_IdAndArchivedAtIsNull(UUID householdId);

  long countByHousehold_IdAndCreatedAtAfter(UUID householdId, OffsetDateTime after);

  Optional<Chore> findByIdAndHousehold_Id(UUID id, UUID householdId);
}

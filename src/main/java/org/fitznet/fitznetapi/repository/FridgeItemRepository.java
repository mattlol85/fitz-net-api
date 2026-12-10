package org.fitznet.fitznetapi.repository;

import java.util.List;
import java.util.Optional;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import org.springframework.stereotype.Repository;

@Repository
@RepositoryRestResource(exported = false)
public interface FridgeItemRepository extends MongoRepository<FridgeItem, String> {

  List<FridgeItem> findByOwnerUsername(String ownerUsername, Pageable pageable);

  Optional<FridgeItem> findByIdAndOwnerUsername(String id, String ownerUsername);

  long countByOwnerUsername(String ownerUsername);
}

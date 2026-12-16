package org.fitznet.fitznetapi.repository;

import org.fitznet.fitznetapi.model.ChristmasTreeLink;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.data.rest.core.annotation.RepositoryRestResource;
import org.springframework.stereotype.Repository;

/** Never exported: the document holds the HubSpace refresh token. */
@Repository
@RepositoryRestResource(exported = false)
public interface ChristmasTreeLinkRepository extends MongoRepository<ChristmasTreeLink, String> {}

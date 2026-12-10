package org.fitznet.fitznetapi.config;

import lombok.extern.slf4j.Slf4j;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.stereotype.Component;

/**
 * Creates the fridge index (owner, then expiry: the list's order). Auto index creation is off in
 * this API, so it is ensured at startup like {@code RecipeIndexInitializer}; a failure is logged
 * and never stops startup.
 */
@Slf4j
@Component
public class FridgeIndexInitializer implements ApplicationRunner {

  private final MongoTemplate mongoTemplate;

  public FridgeIndexInitializer(MongoTemplate mongoTemplate) {
    this.mongoTemplate = mongoTemplate;
  }

  @Override
  public void run(ApplicationArguments args) {
    try {
      mongoTemplate
          .indexOps(FridgeItem.class)
          .createIndex(
              new Index()
                  .on("ownerUsername", Sort.Direction.ASC)
                  .on("expiresOn", Sort.Direction.ASC)
                  .named("owner_expires_on"));
    } catch (RuntimeException e) {
      log.error("Fridge index setup failed; startup continues and it will be retried on next start", e);
    }
  }
}

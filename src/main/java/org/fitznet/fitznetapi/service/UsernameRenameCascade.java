package org.fitznet.fitznetapi.service;

import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.fitznet.fitznetapi.model.AiAttachment;
import org.fitznet.fitznetapi.model.AiConversation;
import org.fitznet.fitznetapi.model.AiMessage;
import org.fitznet.fitznetapi.model.AiPreset;
import org.fitznet.fitznetapi.model.AiUserPrefs;
import org.fitznet.fitznetapi.model.FridgeItem;
import org.fitznet.fitznetapi.model.NodeEnrollmentToken;
import org.fitznet.fitznetapi.model.Recipe;
import org.fitznet.fitznetapi.model.RecipeBook;
import org.fitznet.fitznetapi.model.RecipeImage;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/**
 * Moves everything a user owns to their new username. Owned data is keyed by the username (the
 * {@code ownerUsername} field, or the {@code _id} of {@link AiUserPrefs}), so without this a rename
 * leaves the old records orphaned and the recipe book is lazily recreated empty under the new name.
 *
 * <p>Every step is idempotent: if a rename fails partway, running it again finishes the job.
 * <b>Any new collection keyed by username must be added to {@link #OWNED_BY_OWNER_USERNAME}.</b>
 */
@Slf4j
@Component
public class UsernameRenameCascade {

  /** Collections whose documents carry {@code ownerUsername}. */
  static final List<Class<?>> OWNED_BY_OWNER_USERNAME =
      List.of(
          RecipeBook.class,
          Recipe.class,
          RecipeImage.class,
          FridgeItem.class,
          AiConversation.class,
          AiMessage.class,
          AiPreset.class,
          AiAttachment.class);

  private final MongoTemplate mongoTemplate;

  public UsernameRenameCascade(MongoTemplate mongoTemplate) {
    this.mongoTemplate = mongoTemplate;
  }

  /**
   * True when records are already owned by {@code username}, such as data left behind by a deleted
   * account. Renaming onto that name would merge someone else's data in, and collide with the one
   * book per user ({@code owner_unique}) index.
   */
  public boolean hasOwnedData(String username) {
    Query byOwner = new Query(Criteria.where("ownerUsername").is(username));
    for (Class<?> type : OWNED_BY_OWNER_USERNAME) {
      if (mongoTemplate.exists(byOwner, type)) {
        return true;
      }
    }
    return mongoTemplate.exists(new Query(Criteria.where("_id").is(username)), AiUserPrefs.class);
  }

  /** Reassigns every record owned by {@code from} to {@code to}. Both must be normalized. */
  public void cascade(String from, String to) {
    Query byOwner = new Query(Criteria.where("ownerUsername").is(from));
    Update reassign = new Update().set("ownerUsername", to);
    for (Class<?> type : OWNED_BY_OWNER_USERNAME) {
      long moved = mongoTemplate.updateMulti(byOwner, reassign, type).getModifiedCount();
      if (moved > 0) {
        log.info("Rename {} -> {}: reassigned {} {}", from, to, moved, type.getSimpleName());
      }
    }

    // _id can't be updated in place: insert under the new name, then drop the old document.
    AiUserPrefs prefs = mongoTemplate.findById(from, AiUserPrefs.class);
    if (prefs != null) {
      prefs.setUsername(to);
      mongoTemplate.save(prefs);
      mongoTemplate.remove(new Query(Criteria.where("_id").is(from)), AiUserPrefs.class);
    }

    // Audit field, but keep it pointing at a real account.
    mongoTemplate.updateMulti(
        new Query(Criteria.where("createdByUsername").is(from)),
        new Update().set("createdByUsername", to),
        NodeEnrollmentToken.class);
  }
}

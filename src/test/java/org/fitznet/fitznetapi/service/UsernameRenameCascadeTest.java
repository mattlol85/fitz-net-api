package org.fitznet.fitznetapi.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.data.mongodb.core.mapping.Document;

class UsernameRenameCascadeTest {

  /** A new collection keyed by ownerUsername that the cascade misses would be lost on rename. */
  @Test
  void shouldCoverEveryDocumentOwnedByUsername() throws Exception {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(Document.class));
    Set<Class<?>> owned = new HashSet<>();
    for (BeanDefinition definition : scanner.findCandidateComponents("org.fitznet.fitznetapi.model")) {
      Class<?> type = Class.forName(definition.getBeanClassName());
      try {
        type.getDeclaredField("ownerUsername");
        owned.add(type);
      } catch (NoSuchFieldException notOwned) {
        // not keyed by owner
      }
    }

    assertEquals(owned, new HashSet<>(UsernameRenameCascade.OWNED_BY_OWNER_USERNAME));
  }
}

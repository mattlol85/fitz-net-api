package org.fitznet.fitznetapi.dto.responses;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;

/**
 * The caller's recipe book with categories in display order and a count of all recipes.
 */
public record RecipeBookDto(
    String id,
    String title,
    String coverColor,
    List<RecipeChapterDto> chapters,
    long recipeCount,
    Instant createdAt) {
  @JsonProperty("categories")
  public List<RecipeChapterDto> categories() {
    return chapters;
  }
}

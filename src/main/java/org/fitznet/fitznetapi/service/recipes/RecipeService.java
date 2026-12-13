package org.fitznet.fitznetapi.service.recipes;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bson.types.ObjectId;
import org.fitznet.fitznetapi.dto.requests.RateRecipeRequestDto;
import org.fitznet.fitznetapi.dto.requests.RecipeIngredientDto;
import org.fitznet.fitznetapi.dto.requests.RecipeRequestDto;
import org.fitznet.fitznetapi.dto.responses.DeleteRecipeResponseDto;
import org.fitznet.fitznetapi.dto.responses.IngredientIndexDto;
import org.fitznet.fitznetapi.dto.responses.IngredientIndexEntryDto;
import org.fitznet.fitznetapi.dto.responses.RecipeDto;
import org.fitznet.fitznetapi.dto.responses.RecipeListDto;
import org.fitznet.fitznetapi.dto.responses.RecipeRatingDto;
import org.fitznet.fitznetapi.dto.responses.RecipeRefDto;
import org.fitznet.fitznetapi.dto.responses.RecipeSummaryDto;
import org.fitznet.fitznetapi.model.Recipe;
import org.fitznet.fitznetapi.model.RecipeBook;
import org.fitznet.fitznetapi.model.RecipeIngredient;
import org.fitznet.fitznetapi.repository.RecipeRepository;
import org.fitznet.fitznetapi.repository.RecipeRepositoryCustom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * Recipes in the caller's own book. Every query is scoped to the caller; someone else's recipe is a
 * 404, so its existence is not revealed. On every write the derived {@code ingredientNames} and
 * {@code ingredientTerms} are recomputed by {@link IngredientNormalizer}, and the cover photo is
 * claimed (a replaced or removed photo is deleted).
 */
@Service
public class RecipeService {

  private static final Logger logger = LoggerFactory.getLogger(RecipeService.class);

  /** A personal book holds a few hundred recipes at most; a list or search returns up to this many. */
  public static final int MAX_RESULTS = 500;
  public static final int MAX_SEARCH_INGREDIENTS = 20;
  public static final int MAX_SEARCH_INGREDIENT_CHARS = 80;
  public static final int MAX_QUERY_CHARS = 120;
  public static final double MIN_RATING = 0.5;
  public static final double MAX_RATING = 3;

  private final RecipeRepository recipes;
  private final RecipeBookService books;
  private final RecipeImageService images;

  public RecipeService(RecipeRepository recipes, RecipeBookService books, RecipeImageService images) {
    this.recipes = recipes;
    this.books = books;
    this.images = images;
  }

  // ---- reads -------------------------------------------------------------------------------

  /**
   * The caller's recipes, newest first: every {@code ingredients} value must match (AND), {@code q}
   * is a case-insensitive literal match on the title and {@code categoryId} filters by category.
   */
  public RecipeListDto list(String username, List<String> ingredients, String q, String categoryId) {
    List<String> terms = searchTerms(ingredients);
    String title = blankToNull(q);
    if (title != null && title.length() > MAX_QUERY_CHARS) {
      throw badRequest("q must be at most " + MAX_QUERY_CHARS + " characters");
    }
    String category = blankToNull(categoryId);
    List<String> active = RecipeBookService.categoryIds(books.getOrCreate(username));
    if (category != null && !RecipeRepositoryCustom.UNCATEGORIZED.equals(category) && !active.contains(category)) {
      return new RecipeListDto(List.of(), 0);
    }
    List<RecipeSummaryDto> items =
        recipes.search(username, terms, title, category, active, MAX_RESULTS).stream()
            .map(recipe -> toSummary(recipe, active))
            .toList();
    long total =
        items.size() < MAX_RESULTS
            ? items.size()
            : recipes.countMatching(username, terms, title, category, active);
    return new RecipeListDto(items, total);
  }

  public IngredientIndexDto ingredientIndex(String username) {
    return new IngredientIndexDto(
        recipes.ingredientIndex(username).stream()
            .map(
                row ->
                    new IngredientIndexEntryDto(
                        row.name(),
                        row.recipes().stream().map(r -> new RecipeRefDto(r.id(), r.title())).toList()))
            .toList());
  }

  public RecipeDto get(String username, String id) {
    Recipe recipe = load(username, id);
    return toDto(recipe, RecipeBookService.categoryIds(books.getOrCreate(username)));
  }

  // ---- writes ------------------------------------------------------------------------------

  public RecipeDto create(String username, RecipeRequestDto request) {
    RecipeBook book = books.getOrCreate(username);
    Recipe recipe = fromRequest(book, request, null);
    // The id is chosen up front so the photo can be claimed before the recipe exists.
    recipe.setId(new ObjectId().toHexString());
    if (recipe.getImageId() != null) {
      images.claim(username, recipe.getImageId(), recipe.getId());
    }
    Instant now = now();
    recipe.setOwnerUsername(username);
    recipe.setBookId(book.getId());
    recipe.setCreatedAt(now);
    recipe.setUpdatedAt(now);
    Recipe saved = recipes.save(recipe);
    logger.info("Created recipe {} in book {}", saved.getId(), book.getId());
    return toDto(saved, RecipeBookService.categoryIds(book));
  }

  /** Replaces the recipe's content; {@code createdAt} (the date added) and the rating never change. */
  public RecipeDto update(String username, String id, RecipeRequestDto request) {
    Recipe existing = load(username, id);
    RecipeBook book = books.getOrCreate(username);
    Recipe recipe = fromRequest(book, request, existing);
    String oldImageId = existing.getImageId();
    if (recipe.getImageId() != null && !recipe.getImageId().equals(oldImageId)) {
      images.claim(username, recipe.getImageId(), existing.getId());
    }
    recipe.setId(existing.getId());
    recipe.setOwnerUsername(existing.getOwnerUsername());
    recipe.setBookId(existing.getBookId());
    recipe.setCreatedAt(existing.getCreatedAt());
    recipe.setRating(existing.getRating());
    recipe.setUpdatedAt(now());
    Recipe saved = recipes.save(recipe);
    if (oldImageId != null && !oldImageId.equals(saved.getImageId())) {
      images.delete(oldImageId);
    }
    return toDto(saved, RecipeBookService.categoryIds(book));
  }

  /**
   * Sets the rating to 0.5 to 3 stars in half-star steps, or clears it when {@code rating} is null.
   * Rating is not an edit, so {@code updatedAt} is unchanged.
   */
  public RecipeRatingDto rate(String username, String id, RateRecipeRequestDto request) {
    Recipe recipe = load(username, id);
    Double rating = request == null ? null : request.getRating();
    if (rating != null
        && (!Double.isFinite(rating)
            || rating < MIN_RATING
            || rating > MAX_RATING
            || rating * 2 != Math.rint(rating * 2))) {
      throw badRequest("rating must be 0.5 to 3 in steps of 0.5");
    }
    recipe.setRating(rating);
    Recipe saved = recipes.save(recipe);
    return new RecipeRatingDto(saved.getId(), saved.getRating());
  }

  /** Deletes the recipe and its photo. */
  public DeleteRecipeResponseDto delete(String username, String id) {
    Recipe existing = load(username, id);
    recipes.deleteById(existing.getId());
    images.deleteForRecipe(existing.getId());
    if (existing.getImageId() != null) {
      images.delete(existing.getImageId());
    }
    logger.info("Deleted recipe {}", existing.getId());
    return new DeleteRecipeResponseDto(existing.getId(), true);
  }

  // ---- helpers -----------------------------------------------------------------------------

  private Recipe load(String username, String id) {
    return recipes
        .findByIdAndOwnerUsername(id, username)
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipe not found"));
  }

  /** The normalized, validated content of a request (no id, owner or timestamps yet). */
  private static Recipe fromRequest(RecipeBook book, RecipeRequestDto request, Recipe existing) {
    List<String> active = RecipeBookService.categoryIds(book);
    String chapterId = blankToNull(request.getChapterId());
    List<String> requested = request.getCategoryIds();
    Set<String> categories = new LinkedHashSet<>();
    if (requested != null) {
      requested.stream().map(String::trim).forEach(categories::add);
    } else {
      if (chapterId != null) {
        categories.add(chapterId);
      }
      // A legacy client edits the first assignment. Keep any additional categories.
      if (existing != null) {
        activeCategoryIds(existing, active).stream().skip(1)
            .forEach(categories::add);
      }
    }
    if (!active.containsAll(categories)) {
      throw badRequest("Unknown category id");
    }
    List<RecipeIngredient> ingredients = new ArrayList<>();
    for (RecipeIngredientDto row : request.getIngredients()) {
      String name = row.getName() == null ? "" : row.getName().trim();
      if (IngredientNormalizer.normalize(name).isEmpty()) {
        throw badRequest("Ingredient name must contain a letter or digit");
      }
      ingredients.add(
          new RecipeIngredient(
              blankToNull(row.getQuantity()), blankToNull(row.getUnit()), name, blankToNull(row.getNote())));
    }
    List<String> instructions = request.getInstructions().stream().map(String::trim).toList();
    List<String> names = IngredientNormalizer.names(ingredients.stream().map(RecipeIngredient::name).toList());
    Integer ovenTemp = request.getOvenTemp();
    String ovenTempUnit =
        ovenTemp == null ? null : Objects.requireNonNullElse(blankToNull(request.getOvenTempUnit()), "F");
    return Recipe.builder()
        .chapterId(categories.stream().findFirst().orElse(null))
        .categoryIds(List.copyOf(categories))
        .title(request.getTitle().trim())
        .servings(request.getServings())
        .prepMinutes(request.getPrepMinutes())
        .cookMinutes(request.getCookMinutes())
        .ovenTemp(ovenTemp)
        .ovenTempUnit(ovenTempUnit)
        .ingredients(ingredients)
        .instructions(instructions)
        .imageId(blankToNull(request.getImageId()))
        .ingredientNames(names)
        .ingredientTerms(IngredientNormalizer.terms(names))
        .build();
  }

  private static List<String> searchTerms(List<String> ingredients) {
    if (ingredients == null || ingredients.isEmpty()) {
      return List.of();
    }
    if (ingredients.size() > MAX_SEARCH_INGREDIENTS) {
      throw badRequest("At most " + MAX_SEARCH_INGREDIENTS + " ingredients per search");
    }
    Set<String> terms = new LinkedHashSet<>();
    for (String raw : ingredients) {
      if (raw != null && raw.length() > MAX_SEARCH_INGREDIENT_CHARS) {
        throw badRequest("ingredient must be at most " + MAX_SEARCH_INGREDIENT_CHARS + " characters");
      }
      String term = IngredientNormalizer.normalize(raw);
      if (!term.isEmpty()) {
        terms.add(term);
      }
    }
    return new ArrayList<>(terms);
  }

  private static String blankToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private static ResponseStatusException badRequest(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }

  private static RecipeSummaryDto toSummary(Recipe r, List<String> active) {
    List<String> categories = activeCategoryIds(r, active);
    return new RecipeSummaryDto(
        r.getId(),
        r.getTitle(),
        categories.isEmpty() ? null : categories.getFirst(),
        r.getImageId(),
        r.getServings(),
        r.getPrepMinutes(),
        r.getCookMinutes(),
        Objects.requireNonNullElse(r.getIngredientNames(), List.of()),
        r.getCreatedAt(),
        categories,
        r.getRating());
  }

  private static RecipeDto toDto(Recipe r, List<String> active) {
    List<String> categories = activeCategoryIds(r, active);
    List<RecipeIngredientDto> ingredients =
        r.getIngredients() == null
            ? List.of()
            : r.getIngredients().stream()
                .map(i -> new RecipeIngredientDto(i.quantity(), i.unit(), i.name(), i.note()))
                .toList();
    return new RecipeDto(
        r.getId(),
        r.getTitle(),
        categories.isEmpty() ? null : categories.getFirst(),
        r.getImageId(),
        r.getServings(),
        r.getPrepMinutes(),
        r.getCookMinutes(),
        Objects.requireNonNullElse(r.getIngredientNames(), List.of()),
        r.getCreatedAt(),
        ingredients,
        Objects.requireNonNullElse(r.getInstructions(), List.of()),
        r.getUpdatedAt(),
        categories,
        r.getRating(),
        r.getOvenTemp(),
        r.getOvenTemp() == null ? null : r.getOvenTempUnit());
  }

  private static List<String> categoryIds(Recipe recipe) {
    if (recipe.getCategoryIds() != null) {
      return recipe.getCategoryIds();
    }
    return recipe.getChapterId() == null ? List.of() : List.of(recipe.getChapterId());
  }

  private static List<String> activeCategoryIds(Recipe recipe, List<String> active) {
    return categoryIds(recipe).stream().filter(active::contains).toList();
  }

  /** Mongo stores milliseconds; truncating keeps a write's response equal to later reads. */
  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MILLIS);
  }
}

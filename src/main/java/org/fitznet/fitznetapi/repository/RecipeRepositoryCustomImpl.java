package org.fitznet.fitznetapi.repository;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.fitznet.fitznetapi.model.Recipe;
import org.fitznet.fitznetapi.util.MongoRegex;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

public class RecipeRepositoryCustomImpl implements RecipeRepositoryCustom {

  private final MongoTemplate mongoTemplate;

  public RecipeRepositoryCustomImpl(MongoTemplate mongoTemplate) {
    this.mongoTemplate = mongoTemplate;
  }

  @Override
  public List<Recipe> search(
      String ownerUsername, List<String> terms, String titleQuery, String categoryId,
      List<String> activeCategories, int limit) {
    Query query =
        Query.query(criteria(ownerUsername, terms, titleQuery, categoryId, activeCategories))
            .with(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("_id")))
            .limit(limit);
    query.fields().exclude("ingredients", "instructions", "ingredientTerms");
    return mongoTemplate.find(query, Recipe.class);
  }

  @Override
  public long countMatching(
      String ownerUsername, List<String> terms, String titleQuery, String categoryId,
      List<String> activeCategories) {
    return mongoTemplate.count(
        Query.query(criteria(ownerUsername, terms, titleQuery, categoryId, activeCategories)), Recipe.class);
  }

  private static Criteria criteria(
      String ownerUsername, List<String> terms, String titleQuery, String categoryId,
      List<String> activeCategories) {
    Criteria criteria = Criteria.where("ownerUsername").is(ownerUsername);
    if (terms != null && !terms.isEmpty()) {
      criteria = criteria.and("ingredientTerms").all(terms);
    }
    if (titleQuery != null && !titleQuery.isBlank()) {
      criteria = criteria.and("title").regex(MongoRegex.literal(titleQuery), "i");
    }
    if (UNCATEGORIZED.equals(categoryId)) {
      criteria.orOperator(
          Criteria.where("categoryIds").exists(true).ne(null).nin(activeCategories),
          Criteria.where("categoryIds").isNull().and("chapterId").nin(activeCategories));
    } else if (categoryId != null) {
      criteria.orOperator(
          Criteria.where("categoryIds").is(categoryId),
          Criteria.where("categoryIds").isNull().and("chapterId").is(categoryId));
    }
    return criteria;
  }

  @Override
  public List<IndexRow> ingredientIndex(String ownerUsername) {
    Aggregation aggregation =
        Aggregation.newAggregation(
            Aggregation.match(Criteria.where("ownerUsername").is(ownerUsername)),
            Aggregation.project("title", "ingredientNames"),
            Aggregation.unwind("ingredientNames"),
            Aggregation.group("ingredientNames")
                .addToSet(new Document("id", "$_id").append("title", "$title"))
                .as("recipes"),
            Aggregation.sort(Sort.Direction.ASC, "_id"));
    List<IndexRow> rows = new ArrayList<>();
    for (Document row : mongoTemplate.aggregate(aggregation, Recipe.class, Document.class)) {
      List<RecipeRef> recipes = new ArrayList<>();
      for (Document ref : row.getList("recipes", Document.class)) {
        recipes.add(new RecipeRef(ref.get("id").toString(), ref.getString("title")));
      }
      recipes.sort(
          Comparator.comparing((RecipeRef r) -> r.title() == null ? "" : r.title().toLowerCase())
              .thenComparing(RecipeRef::id));
      rows.add(new IndexRow(row.getString("_id"), recipes));
    }
    return rows;
  }

  @Override
  public Map<String, Long> countByCategory(String ownerUsername) {
    Aggregation aggregation =
        Aggregation.newAggregation(
            Aggregation.match(Criteria.where("ownerUsername").is(ownerUsername)),
            context -> new Document("$project", new Document("categoryIds",
                new Document("$ifNull", List.of("$categoryIds", List.of("$chapterId"))))),
            Aggregation.unwind("categoryIds"),
            Aggregation.group("categoryIds").count().as("count"));
    Map<String, Long> counts = new HashMap<>();
    for (Document row : mongoTemplate.aggregate(aggregation, Recipe.class, Document.class)) {
      String id = row.getString("_id");
      if (id != null) {
        counts.put(id, ((Number) row.get("count")).longValue());
      }
    }
    return counts;
  }

}

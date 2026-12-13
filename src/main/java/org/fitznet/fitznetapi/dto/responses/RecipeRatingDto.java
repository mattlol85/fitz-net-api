package org.fitznet.fitznetapi.dto.responses;

/** Response of {@code PUT /recipes/{id}/rating}: the recipe and its new rating (null when cleared). */
public record RecipeRatingDto(String id, Double rating) {}

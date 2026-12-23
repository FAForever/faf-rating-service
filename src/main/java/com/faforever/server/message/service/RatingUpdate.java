package com.faforever.server.message.service;

import com.faforever.server.domain.GameOutcome;
import com.fasterxml.jackson.annotation.JsonProperty;

public record RatingUpdate(
        int gameId,
        int playerId,
        @JsonProperty("rating_type") String leaderboardTechnicalName,
        double newRatingMean,
        double newRatingDeviation,
        double oldRatingMean,
        double oldRatingDeviation,
        GameOutcome outcome
) {}

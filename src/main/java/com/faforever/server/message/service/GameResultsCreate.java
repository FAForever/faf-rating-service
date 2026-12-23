package com.faforever.server.message.service;

import com.fasterxml.jackson.annotation.JsonProperty;

public record GameResultsCreate(
        int gameId,
        @JsonProperty("rating_type")
        String leaderboardTechnicalName
) {}

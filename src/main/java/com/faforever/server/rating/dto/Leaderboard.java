package com.faforever.server.rating.dto;

import org.jspecify.annotations.Nullable;

public record Leaderboard(
        int id,
        String technicalName,
        @Nullable
        Leaderboard initializer
) {}

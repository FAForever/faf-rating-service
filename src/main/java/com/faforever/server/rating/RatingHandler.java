package com.faforever.server.rating;

import com.faforever.server.interceptor.cdi.MDCPopulated;
import com.faforever.server.message.service.GameResultsCreate;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.Leaderboard;
import io.micrometer.core.annotation.Timed;
import io.smallrye.reactive.messaging.annotations.Blocking;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.reactive.messaging.Incoming;

import java.util.List;

@Slf4j
@ApplicationScoped
class RatingHandler {

    private final RatingHandlerRepository ratingHandlerRepository;
    private final RatingService ratingService;

    private final RatingMetrics ratingMetrics;

    public RatingHandler(RatingHandlerRepository ratingHandlerRepository, RatingService ratingService, RatingMetrics ratingMetrics) {
        this.ratingHandlerRepository = ratingHandlerRepository;
        this.ratingService = ratingService;
        this.ratingMetrics = ratingMetrics;
    }

    @Incoming("game-results-create")
    @Blocking
    @MDCPopulated
    @Timed(value = "faf.rating.update", histogram = true)
    void onRateRequest(GameResultsCreate message) {
        int gameId = message.gameId();
        LOG.debug("Received results for a {} game", message.leaderboardTechnicalName());
        // Every finished non-coop game is announced, including the unranked ones, so this is expected
        if (!ratingHandlerRepository.isGameValid(gameId)) {
            LOG.info("Not rating game, it isn't valid");
            ratingMetrics.invalidGame();
            return;
        }

        Leaderboard leaderboard = ratingHandlerRepository.findLeaderboard(message.leaderboardTechnicalName())
                                                         .orElseThrow(() -> new IllegalArgumentException(
                                                                 "No leaderboard with name %s".formatted(
                                                                         message.leaderboardTechnicalName())));

        List<GameRateDetails.Team> teams = ratingHandlerRepository.loadTeamDetails(gameId);
        LOG.debug("Loaded teams {}", teams);
        ratingService.rate(new GameRateDetails(gameId, leaderboard, teams));
    }


}

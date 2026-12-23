package com.faforever.server.rating;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.domain.GameValidity;
import com.faforever.server.domain.LeaderboardRatingEntity;
import com.faforever.server.domain.LeaderboardRatingJournalEntity;
import com.faforever.server.message.service.RatingUpdate;
import com.faforever.server.rating.dto.GamePlayerStats;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.Leaderboard;
import com.faforever.server.rating.RatingMetrics.GlobalAdjustment;
import com.faforever.server.rating.dto.PlayerRating;
import io.micrometer.core.annotation.Timed;
import jakarta.enterprise.context.ApplicationScoped;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.reactive.messaging.Channel;
import org.eclipse.microprofile.reactive.messaging.Emitter;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@ApplicationScoped
class RatingService {

    private static final Leaderboard GLOBAL_LEADERBOARD = new Leaderboard(1, "global", null);

    private final TwoTeamTrueSkillService twoTeamTrueSkillService;

    private final Emitter<RatingUpdate> ratingUpdateEmitter;

    private final RatingServiceRepository ratingServiceRepository;

    private final RatingMetrics ratingMetrics;

    private final double adjustmentMaxRating;

    public RatingService(TwoTeamTrueSkillService twoTeamTrueSkillService,
                         @Channel("rating-update") Emitter<RatingUpdate> ratingUpdateEmitter,
                         RatingServiceRepository ratingServiceRepository, RatingMetrics ratingMetrics,
                         @ConfigProperty(name = "faf.rating.adjustment-max-rating") double adjustmentMaxRating) {
        this.twoTeamTrueSkillService = twoTeamTrueSkillService;
        this.ratingUpdateEmitter = ratingUpdateEmitter;
        this.ratingServiceRepository = ratingServiceRepository;
        this.adjustmentMaxRating = adjustmentMaxRating;
        this.ratingMetrics = ratingMetrics;
    }

    @Timed(value = "faf.rating.rate", histogram = true)
    void rate(GameRateDetails gameRateDetails) {
        // This done for backwards compatibility reasons. Technically the game service should fully own the validity column
        // however since the UNKNOWN_RESULT really indicates a rating problem the rating service owns it. Ideally
        // rating validity is moved out of the game validity
        if (!hasKnownResult(gameRateDetails.teams())) {
            LOG.warn("Game {} has no known result, marking it {}: {}", gameRateDetails.gameId(),
                     GameValidity.UNKNOWN_RESULT,
                     gameRateDetails.teams().stream().map(GameRateDetails.Team::outcome).toList());
            ratingServiceRepository.updateGameValidity(gameRateDetails.gameId(), GameValidity.UNKNOWN_RESULT);
            ratingMetrics.unknownResultGame();
            return;
        }

        GameRateDetails.Team winningTeam = gameRateDetails.teams()
                                                          .stream()
                                                          .filter(team -> team.outcome() == GameOutcome.VICTORY)
                                                          .findFirst()
                                                          .orElse(null);

        Map<Integer, GamePlayerStats> playerGamePlayerStats = gameRateDetails.teams()
                                                                             .stream()
                                                                             .map(GameRateDetails.Team::playerStats)
                                                                             .flatMap(Collection::stream)
                                                                             .collect(Collectors.toMap(
                                                                                     GamePlayerStats::playerId,
                                                                                     Function.identity()));

        Leaderboard leaderboard = gameRateDetails.leaderboard();

        Map<Integer, Map<Integer, LeaderboardRatingEntity>> playerLeaderboardRatings = ratingServiceRepository.loadLeaderboardRatings(
                                                                                                                      playerGamePlayerStats.keySet())
                                                                                                              .stream()
                                                                                                              .collect(
                                                                                                                      Collectors.groupingBy(
                                                                                                                              LeaderboardRatingEntity::getPlayerId,
                                                                                                                              Collectors.toMap(
                                                                                                                                      LeaderboardRatingEntity::getLeaderboardId,
                                                                                                                                      Function.identity())));

        Map<Integer, PlayerRating> currentPlayerRatings = computeCurrentPlayerRatingsForLeaderboard(
                playerGamePlayerStats.keySet(), playerLeaderboardRatings, leaderboard);

        Map<Integer, PlayerRating> newPlayerRatings = twoTeamTrueSkillService.rate(gameRateDetails.teams(),
                                                                                   currentPlayerRatings);

        List<LeaderboardRatingEntity> updatedLeaderboardRatings = new ArrayList<>();
        List<LeaderboardRatingJournalEntity> newLeaderboardRatingJournals = new ArrayList<>();
        List<RatingUpdate> ratingUpdates = new ArrayList<>();
        gameRateDetails.teams().forEach(team -> {
            GameOutcome outcome;
            if (winningTeam == team) {
                outcome = GameOutcome.VICTORY;
            } else if (winningTeam == null) {
                outcome = GameOutcome.DRAW;
            } else {
                outcome = GameOutcome.DEFEAT;
            }
            boolean win = outcome == GameOutcome.VICTORY;
            team.playerStats().forEach(playerStats -> {
                int playerId = playerStats.playerId();
                LeaderboardRatingEntity leaderboardRatingEntity = playerLeaderboardRatings.getOrDefault(playerId,
                                                                                                        Map.of())
                                                                                          .get(leaderboard.id());
                if (leaderboardRatingEntity == null) {
                    PlayerRating currentPlayerRating = currentPlayerRatings.get(playerId);
                    if (currentPlayerRating == null) {
                        throw new IllegalStateException("Player does not have initial rating");
                    }

                    leaderboardRatingEntity = new LeaderboardRatingEntity(playerId, leaderboard.id(),
                                                                          currentPlayerRating.mean(),
                                                                          currentPlayerRating.deviation());
                    ratingMetrics.ratingCreated(leaderboard);
                }
                PlayerRating newPlayerRating = newPlayerRatings.get(playerId);
                if (newPlayerRating == null) {
                    throw new IllegalStateException("No new rating for player id %d".formatted(playerId));
                }

                LeaderboardRatingJournalEntity leaderboardRatingJournalEntity = leaderboardRatingEntity.updateRating(
                        playerStats.id(), newPlayerRating, win);
                LOG.debug("Player {} ({}) {} rating: {} -> {}", playerId, outcome, leaderboard.technicalName(),
                          currentPlayerRatings.get(playerId), newPlayerRating);
                ratingMetrics.ratingChanged(leaderboard, outcome, leaderboardRatingJournalEntity.getBeforeMean(),
                                            leaderboardRatingJournalEntity.getAfterMean());
                updatedLeaderboardRatings.add(leaderboardRatingEntity);
                newLeaderboardRatingJournals.add(leaderboardRatingJournalEntity);
                ratingUpdates.add(new RatingUpdate(gameRateDetails.gameId(), playerId, leaderboard.technicalName(),
                                                   leaderboardRatingJournalEntity.getAfterMean(),
                                                   leaderboardRatingJournalEntity.getAfterDeviation(),
                                                   leaderboardRatingJournalEntity.getBeforeMean(),
                                                   leaderboardRatingJournalEntity.getBeforeDeviation(), outcome));
            });
        });

        if (leaderboard.id() != GLOBAL_LEADERBOARD.id()) {
            Map<Integer, PlayerRating> currentGlobalPlayerRatings = computeCurrentPlayerRatingsForLeaderboard(
                    playerGamePlayerStats.keySet(), playerLeaderboardRatings, GLOBAL_LEADERBOARD);

            gameRateDetails.teams().forEach(team -> {
                GameOutcome outcome;
                if (winningTeam == team) {
                    outcome = GameOutcome.VICTORY;
                } else if (winningTeam == null) {
                    outcome = GameOutcome.DRAW;
                } else {
                    outcome = GameOutcome.DEFEAT;
                }
                boolean win = outcome == GameOutcome.VICTORY;
                team.playerStats().forEach(playerStats -> {
                    int playerId = playerStats.playerId();
                    PlayerRating currentPlayerRating = currentPlayerRatings.get(playerId);
                    PlayerRating currentPlayerGlobalRating = currentGlobalPlayerRatings.get(playerId);

                    if (currentPlayerRating == null ||
                        currentPlayerGlobalRating == null ||
                        currentPlayerRating.displayedRating() < currentPlayerGlobalRating.displayedRating()) {
                        LOG.debug(
                                "Not adjusting player {} global rating, their {} rating {} displays below their global rating {}",
                                playerId, leaderboard.technicalName(), currentPlayerRating, currentPlayerGlobalRating);
                        ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.BELOW_GLOBAL);
                        return;
                    }

                    Map<Integer, PlayerRating> currentAdjustedPlayerRating = new HashMap<>(currentPlayerRatings);
                    currentAdjustedPlayerRating.put(playerId, currentGlobalPlayerRatings.get(playerId));
                    Map<Integer, PlayerRating> newAdjustedPlayerRating = twoTeamTrueSkillService.rate(
                            gameRateDetails.teams(), currentAdjustedPlayerRating);
                    PlayerRating newPlayerAdjustedRating = newAdjustedPlayerRating.get(playerId);
                    if (newPlayerAdjustedRating == null) {
                        throw new IllegalStateException("No new adjusted rating for player id %d".formatted(playerId));
                    }

                    if (currentPlayerGlobalRating.displayedRating() >= newPlayerAdjustedRating.displayedRating()) {
                        LOG.debug("Not adjusting player {} global rating, it wouldn't go up: {} -> {}", playerId,
                                  currentPlayerGlobalRating, newPlayerAdjustedRating);
                        ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.NOT_HIGHER);
                        return;
                    }
                    if (newPlayerAdjustedRating.displayedRating() > adjustmentMaxRating) {
                        LOG.debug("Not adjusting player {} global rating, it would display above {}: {} -> {}",
                                  playerId, adjustmentMaxRating, currentPlayerGlobalRating, newPlayerAdjustedRating);
                        ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.ABOVE_MAXIMUM);
                        return;
                    }

                    LeaderboardRatingEntity leaderboardRatingEntity = playerLeaderboardRatings.getOrDefault(playerId,
                                                                                                            Map.of())
                                                                                              .get(GLOBAL_LEADERBOARD.id());
                    if (leaderboardRatingEntity == null) {
                        leaderboardRatingEntity = new LeaderboardRatingEntity(playerId, GLOBAL_LEADERBOARD.id(),
                                                                              currentPlayerGlobalRating.mean(),
                                                                              currentPlayerGlobalRating.deviation());
                        ratingMetrics.ratingCreated(GLOBAL_LEADERBOARD);
                    }

                    LeaderboardRatingJournalEntity leaderboardRatingJournalEntity = leaderboardRatingEntity.updateRating(
                            playerStats.id(), newPlayerAdjustedRating, win);
                    LOG.debug("Player {} ({}) global rating adjusted: {} -> {}", playerId, outcome,
                              currentPlayerGlobalRating, newPlayerAdjustedRating);
                    ratingMetrics.globalAdjustment(leaderboard, GlobalAdjustment.APPLIED);
                    ratingMetrics.ratingChanged(GLOBAL_LEADERBOARD, outcome, leaderboardRatingJournalEntity.getBeforeMean(),
                                            leaderboardRatingJournalEntity.getAfterMean());
                    updatedLeaderboardRatings.add(leaderboardRatingEntity);
                    newLeaderboardRatingJournals.add(leaderboardRatingJournalEntity);
                    ratingUpdates.add(
                            new RatingUpdate(gameRateDetails.gameId(), playerId, GLOBAL_LEADERBOARD.technicalName(),
                                             leaderboardRatingJournalEntity.getAfterMean(),
                                             leaderboardRatingJournalEntity.getAfterDeviation(),
                                             leaderboardRatingJournalEntity.getBeforeMean(),
                                             leaderboardRatingJournalEntity.getBeforeDeviation(), outcome));
                });
            });
        }

        ratingServiceRepository.saveNewLeaderboardRatings(updatedLeaderboardRatings, newLeaderboardRatingJournals);
        ratingUpdates.forEach(ratingUpdateEmitter::send);
        ratingMetrics.gameRated(leaderboard, winningTeam == null);
        LOG.info("Rated {} game ({}): {} {} ratings, {} global ratings adjusted", leaderboard.technicalName(),
                 winningTeam == null ? "draw" : "decided", playerGamePlayerStats.size(), leaderboard.technicalName(),
                 updatedLeaderboardRatings.size() - playerGamePlayerStats.size());
    }

    /// Whether the teams' results decide the game: exactly one team won (the others may have unknown results), every
    /// team drew, or no team won, drew or has an unknown result (every team lost, a draw).
    ///
    /// Duplicates faf-game-service's `GameResults.computeOutcomeValidity`, which marks other games
    /// [GameValidity#UNKNOWN_RESULT] before they reach this service. Keep the two in step.
    static boolean hasKnownResult(List<GameRateDetails.Team> teams) {
        Map<GameOutcome, Long> teamsByOutcome = teams.stream()
                                                     .collect(Collectors.groupingBy(GameRateDetails.Team::outcome,
                                                                                    Collectors.counting()));
        long victoriousTeams = teamsByOutcome.getOrDefault(GameOutcome.VICTORY, 0L);
        if (teamsByOutcome.containsKey(GameOutcome.UNKNOWN) && victoriousTeams != 1) {
            return false;
        }
        if (victoriousTeams > 1) {
            return false;
        }
        return !teamsByOutcome.containsKey(GameOutcome.DRAW) || teamsByOutcome.size() == 1;
    }

    private Map<Integer, PlayerRating> computeCurrentPlayerRatingsForLeaderboard(Set<Integer> playerIds,
                                                                                 Map<Integer, Map<Integer, LeaderboardRatingEntity>> playerLeaderboardRatings,
                                                                                 Leaderboard leaderboard) {
        int originalLeaderboardId = leaderboard.id();
        String technicalName = leaderboard.technicalName();
        List<Integer> orderedLeaderboardIds = new ArrayList<>();
        do {
            orderedLeaderboardIds.add(leaderboard.id());
            leaderboard = leaderboard.initializer();
        } while (leaderboard != null);
        return playerIds.stream().map(playerId -> {
            Map<Integer, LeaderboardRatingEntity> leaderboardRatings = playerLeaderboardRatings.getOrDefault(playerId,
                                                                                                             Map.of());
            PlayerRating playerRating = orderedLeaderboardIds.stream()
                                                             .map(leaderboardRatings::get)
                                                             .filter(Objects::nonNull)
                                                             .findFirst()
                                                             .map(leaderboardRating -> {
                                                                 if (leaderboardRating.getLeaderboardId() != originalLeaderboardId) {
                                                                     LOG.debug("Player {} has no {} rating, starting from their rating on leaderboard {}",
                                                                               playerId, technicalName,
                                                                               leaderboardRating.getLeaderboardId());
                                                                 }
                                                                 double mean = leaderboardRating.getMean();
                                                                 double deviation = leaderboardRating.getLeaderboardId() ==
                                                                                    originalLeaderboardId ||
                                                                                    leaderboardRating.getDeviation() >
                                                                                    250 ?
                                                                                    leaderboardRating.getDeviation() :
                                                                                    Math.min(
                                                                                            leaderboardRating.getDeviation() +
                                                                                            150, 250);
                                                                 return new PlayerRating(mean, deviation);
                                                             })
                                                             .orElseGet(() -> {
                                                                 LOG.debug("Player {} has no {} rating, starting from the initial rating",
                                                                           playerId, technicalName);
                                                                 PlayerRating initialRating = twoTeamTrueSkillService.initialRating();
                                                                 return new PlayerRating(initialRating.mean(),
                                                                                         initialRating.deviation());
                                                             });
            return Map.entry(playerId, playerRating);
        }).collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }
}

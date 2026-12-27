package com.faforever.server.rating;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.rating.RatingMetrics.GameResult;
import com.faforever.server.rating.RatingMetrics.GlobalAdjustment;
import com.faforever.server.rating.dto.Leaderboard;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalTo;

class RatingMetricsTest {

    private static final Leaderboard GLOBAL = new Leaderboard(1, "global", null);
    private static final Leaderboard LADDER = new Leaderboard(2, "ladder_1v1", GLOBAL);

    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final RatingMetrics ratingMetrics = new RatingMetrics(meterRegistry);

    @Test
    void countsInvalidGames() {
        ratingMetrics.invalidGame();

        assertThat(meterRegistry.get("faf.rating.invalid").counter().count(), equalTo(1.0));
    }

    @Test
    void countsGamesByLeaderboardAndResult() {
        ratingMetrics.gameResult(LADDER, GameResult.DECIDED);
        ratingMetrics.gameResult(LADDER, GameResult.DRAW);
        ratingMetrics.gameResult(LADDER, GameResult.UNKNOWN);
        ratingMetrics.gameResult(LADDER, GameResult.UNKNOWN);
        ratingMetrics.gameResult(GLOBAL, GameResult.DECIDED);

        assertThat(count("faf.rating.games", "leaderboard", "ladder_1v1", "result", "decided"), equalTo(1.0));
        assertThat(count("faf.rating.games", "leaderboard", "ladder_1v1", "result", "draw"), equalTo(1.0));
        assertThat(count("faf.rating.games", "leaderboard", "ladder_1v1", "result", "unknown"), equalTo(2.0));
        assertThat(count("faf.rating.games", "leaderboard", "global", "result", "decided"), equalTo(1.0));
    }

    @Test
    void countsCreatedRatingsByLeaderboard() {
        ratingMetrics.ratingCreated(GLOBAL);
        ratingMetrics.ratingCreated(GLOBAL);

        assertThat(count("faf.rating.new", "leaderboard", "global"), equalTo(2.0));
    }

    @Test
    void recordsHowFarTheMeanMovedInEitherDirection() {
        ratingMetrics.ratingChanged(LADDER, GameOutcome.VICTORY, 1500, 1530);
        ratingMetrics.ratingChanged(LADDER, GameOutcome.VICTORY, 1500, 1520);
        ratingMetrics.ratingChanged(LADDER, GameOutcome.DEFEAT, 1500, 1470);

        DistributionSummary victories = meterRegistry.get("faf.rating.mean.change")
                                                     .tags("leaderboard", "ladder_1v1", "outcome", "VICTORY")
                                                     .summary();
        assertThat(victories.count(), equalTo(2L));
        assertThat(victories.totalAmount(), equalTo(50.0));
        assertThat(meterRegistry.get("faf.rating.mean.change")
                                .tags("leaderboard", "ladder_1v1", "outcome", "DEFEAT")
                                .summary()
                                .totalAmount(), equalTo(30.0));
    }

    @Test
    void countsGlobalAdjustmentsByLeaderboardAndResult() {
        ratingMetrics.globalAdjustment(LADDER, GlobalAdjustment.APPLIED);
        ratingMetrics.globalAdjustment(LADDER, GlobalAdjustment.BELOW_GLOBAL);
        ratingMetrics.globalAdjustment(LADDER, GlobalAdjustment.NOT_HIGHER);
        ratingMetrics.globalAdjustment(LADDER, GlobalAdjustment.ABOVE_MAXIMUM);
        ratingMetrics.globalAdjustment(LADDER, GlobalAdjustment.ABOVE_MAXIMUM);

        assertThat(count("faf.rating.global-adjustment", "leaderboard", "ladder_1v1", "result", "applied"),
                   equalTo(1.0));
        assertThat(count("faf.rating.global-adjustment", "leaderboard", "ladder_1v1", "result", "below_global"),
                   equalTo(1.0));
        assertThat(count("faf.rating.global-adjustment", "leaderboard", "ladder_1v1", "result", "not_higher"),
                   equalTo(1.0));
        assertThat(count("faf.rating.global-adjustment", "leaderboard", "ladder_1v1", "result", "above_maximum"),
                   equalTo(2.0));
    }

    private double count(String name, String... tags) {
        return meterRegistry.get(name).tags(tags).counter().count();
    }
}

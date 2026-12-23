package com.faforever.server.rating;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.rating.dto.Leaderboard;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.enterprise.context.ApplicationScoped;

import java.util.Locale;

@ApplicationScoped
class RatingMetrics {

    enum GlobalAdjustment {
        APPLIED,
        BELOW_GLOBAL,
        NOT_HIGHER,
        ABOVE_MAXIMUM;

        private final String tag = name().toLowerCase(Locale.ROOT);
    }

    private final MeterRegistry meterRegistry;
    private final Counter invalidGameCounter;
    private final Counter unknownResultGameCounter;

    RatingMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.invalidGameCounter = meterRegistry.counter("faf.rating.invalid");
        this.unknownResultGameCounter = meterRegistry.counter("faf.rating.unknown-result");
    }

    void invalidGame() {
        invalidGameCounter.increment();
    }

    void unknownResultGame() {
        unknownResultGameCounter.increment();
    }

    void gameRated(Leaderboard leaderboard, boolean draw) {
        meterRegistry.counter("faf.rating.games", "leaderboard", leaderboard.technicalName(), "result",
                              draw ? "draw" : "decided").increment();
    }

    void ratingCreated(Leaderboard leaderboard) {
        meterRegistry.counter("faf.rating.new", "leaderboard", leaderboard.technicalName()).increment();
    }

    void ratingChanged(Leaderboard leaderboard, GameOutcome outcome, double beforeMean, double afterMean) {
        DistributionSummary.builder("faf.rating.mean.change")
                           .description("How far a game moved a player's rating mean, in either direction")
                           .tags("leaderboard", leaderboard.technicalName(), "outcome", outcome.name())
                           .publishPercentileHistogram()
                           .register(meterRegistry)
                           .record(Math.abs(afterMean - beforeMean));
    }

    void globalAdjustment(Leaderboard leaderboard, GlobalAdjustment result) {
        meterRegistry.counter("faf.rating.global-adjustment", "leaderboard", leaderboard.technicalName(), "result",
                              result.tag).increment();
    }
}

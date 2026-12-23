package com.faforever.server.config;

import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;

@ConfigMapping(prefix = "faf.rating.trueskill")
public interface TrueSkillProperties {

    @WithDefault("1500")
    double initialMean();

    @WithDefault("500")
    double initialDeviation();

    @WithDefault("240")
    double beta();

    @WithDefault("10")
    double dynamicsFactor();

    @WithDefault("0.1")
    double drawProbability();

}

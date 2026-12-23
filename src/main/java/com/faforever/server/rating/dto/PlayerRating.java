package com.faforever.server.rating.dto;

public record PlayerRating(double mean, double deviation) {

    public double displayedRating() {
        return mean - 3 * deviation;
    }

}

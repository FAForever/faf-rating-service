package com.faforever.server.integration;

import com.faforever.server.domain.GameOutcome;
import com.faforever.server.domain.GameValidity;
import jakarta.enterprise.context.ApplicationScoped;
import org.hibernate.SessionFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/// The scripts run outside any transaction, so the application sees the data as soon as they have run. Each runs as
/// one statement (`allowMultiQueries` in the `%test` profile).
@ApplicationScoped
class TestDatabase {

    private static final String TEST_DATA = "db/integration-test-data.sql";
    private static final String CLEANUP = "db/integration-test-cleanup.sql";

    private final javax.sql.DataSource dataSource;
    private final SessionFactory sessionFactory;
    private final String testData = readScript(TEST_DATA);
    private final String cleanup = readScript(CLEANUP);

    TestDatabase(javax.sql.DataSource dataSource,
                SessionFactory sessionFactory) {
        this.dataSource = dataSource;
        this.sessionFactory = sessionFactory;
    }

    void loadTestData() {
        execute(TEST_DATA, testData);
    }

    void cleanUp() {
        execute(CLEANUP, cleanup);
    }

    /// Inserts a finished FAF game hosted by its first player, as faf-game-service records it before it publishes
    /// the game's results.
    void insertGame(int gameId, GameValidity validity, GamePlayer... players) {
        try (Connection connection = dataSource.getConnection()) {
            try (PreparedStatement game = connection.prepareStatement("""
                    INSERT INTO game_stats (id, gameType, gameMod, host, gameName, validity, endTime)
                    VALUES (?, 'DEMORALIZATION', 0, ?, 'Integration Game', ?, CURRENT_TIMESTAMP)
                    """)) {
                game.setInt(1, gameId);
                game.setInt(2, players[0].playerId());
                game.setInt(3, validity.getValue());
                game.executeUpdate();
            }
            try (PreparedStatement player = connection.prepareStatement("""
                    INSERT INTO game_player_stats (gameId, playerId, AI, faction, color, team, place, mean, deviation,
                                                   result)
                    VALUES (?, ?, 0, 1, ?, ?, ?, 0, 0, ?)
                    """)) {
                for (int i = 0; i < players.length; i++) {
                    player.setInt(1, gameId);
                    player.setInt(2, players[i].playerId());
                    player.setInt(3, i + 1);
                    player.setInt(4, players[i].team());
                    player.setInt(5, i);
                    player.setString(6, players[i].result().name());
                    player.addBatch();
                }
                player.executeBatch();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Inserting game " + gameId + " failed", e);
        }
    }

    Optional<Rating> rating(int playerId, int leaderboardId) {
        return query("""
                     SELECT mean, deviation, total_games, won_games FROM leaderboard_rating
                     WHERE login_id = ? AND leaderboard_id = ?
                     """, statement -> {
            statement.setInt(1, playerId);
            statement.setInt(2, leaderboardId);
        }, row -> new Rating(row.getDouble(1), row.getDouble(2), row.getInt(3), row.getInt(4))).stream().findFirst();
    }

    /// The game's journal entries, with the player each refers to through its `game_player_stats` row.
    List<JournalEntry> journal(int gameId) {
        return query("""
                     SELECT s.playerId, j.leaderboard_id, j.rating_mean_before, j.rating_deviation_before,
                            j.rating_mean_after, j.rating_deviation_after
                     FROM leaderboard_rating_journal j
                     JOIN game_player_stats s ON s.id = j.game_player_stats_id
                     WHERE s.gameId = ?
                     ORDER BY j.id
                     """, statement -> statement.setInt(1, gameId),
                     row -> new JournalEntry(row.getInt(1), row.getInt(2), row.getDouble(3), row.getDouble(4),
                                             row.getDouble(5), row.getDouble(6)));
    }

    int validity(int gameId) {
        return query("SELECT validity FROM game_stats WHERE id = ?", statement -> statement.setInt(1, gameId),
                     row -> row.getInt(1)).getFirst();
    }

    private <T> List<T> query(String sql, SqlConsumer<PreparedStatement> parameters, SqlFunction<ResultSet, T> mapper) {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            parameters.accept(statement);
            List<T> rows = new ArrayList<>();
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    rows.add(mapper.apply(resultSet));
                }
            }
            return rows;
        } catch (SQLException e) {
            throw new IllegalStateException("Running " + sql + " failed", e);
        }
    }

    record GamePlayer(int playerId, int team, GameOutcome result) {}

    record Rating(double mean, double deviation, int totalGames, int wonGames) {}

    record JournalEntry(int playerId, int leaderboardId, double beforeMean, double beforeDeviation, double afterMean,
                        double afterDeviation) {}

    @FunctionalInterface
    private interface SqlConsumer<T> {
        void accept(T value) throws SQLException;
    }

    @FunctionalInterface
    private interface SqlFunction<T, R> {
        R apply(T value) throws SQLException;
    }

    private void execute(String name, String script) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            try {
                statement.execute(script);
            } finally {
                // The cleanup script turns foreign key checks off for its session. Turn them back on even when the
                // script failed halfway, because the connection goes back to the application's pool
                statement.execute("SET FOREIGN_KEY_CHECKS = 1");
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Running " + name + " failed", e);
        }
    }

    private static String readScript(String resource) {
        try (InputStream in = TestDatabase.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException(resource + " is not on the test classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read " + resource, e);
        }
    }
}

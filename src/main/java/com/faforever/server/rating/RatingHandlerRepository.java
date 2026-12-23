package com.faforever.server.rating;

import com.faforever.server.domain.GamePlayerStatsEntity;
import com.faforever.server.domain.LeaderboardEntity;
import com.faforever.server.domain._GamePlayerStatsEntity;
import com.faforever.server.domain._LeaderboardEntity;
import com.faforever.server.rating.dto.GamePlayerStats;
import com.faforever.server.rating.dto.GameRateDetails;
import com.faforever.server.rating.dto.Leaderboard;
import io.quarkus.cache.CacheResult;
import jakarta.data.repository.By;
import jakarta.data.repository.Find;
import jakarta.data.repository.Query;
import jakarta.data.repository.Repository;
import jakarta.data.repository.Select;
import jakarta.transaction.Transactional;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

@Repository
@Transactional
interface RatingHandlerRepository {

    int FFA_TEAM = 1;

    @Query("select g.validity = com.faforever.server.domain.GameValidity.VALID from GameEntity g where g.id = :gameId")
    boolean isGameValid(int gameId);

    @Transactional(Transactional.TxType.MANDATORY)
    @Find(LeaderboardEntity.class)
    Optional<LeaderboardEntity> findLeaderboardEntity(@By(_LeaderboardEntity.TECHNICAL_NAME) String technicalName);

    @CacheResult(cacheName = "leaderboard")
    default Optional<Leaderboard> findLeaderboard(String technicalName) {
        return findLeaderboardEntity(technicalName).map(
                leaderboardEntity -> toLeaderboard(leaderboardEntity, new HashSet<>()));
    }

    private static @Nullable Leaderboard toLeaderboard(@Nullable LeaderboardEntity leaderboardEntity,
                                                       Set<Integer> seenLeaderboardIds) {
        if (leaderboardEntity == null ||
            leaderboardEntity.getId() == null ||
            !seenLeaderboardIds.add(leaderboardEntity.getId())) {
            return null;
        }

        return new Leaderboard(leaderboardEntity.getId(), leaderboardEntity.getTechnicalName(),
                               toLeaderboard(leaderboardEntity.getInitializerLeaderboard(), seenLeaderboardIds));
    }

    @Transactional(Transactional.TxType.MANDATORY)
    @Find(GamePlayerStatsEntity.class)
    @Select("id")
    @Select("playerId")
    @Select("teamIndex")
    @Select("outcome")
    List<GamePlayerStats> loadGamePlayers(@By(_GamePlayerStatsEntity.GAME_ID) int gameId);

    default List<GameRateDetails.Team> loadTeamDetails(int gameId) {
        return teams(loadGamePlayers(gameId));
    }

    private static List<GameRateDetails.Team> teams(List<GamePlayerStats> playerStats) {
        Map<Integer, List<GamePlayerStats>> teamsByIndex = new HashMap<>();
        List<GameRateDetails.Team> teams = new ArrayList<>();
        for (GamePlayerStats stats : playerStats) {
            if (stats.teamIndex() == FFA_TEAM) {
                teams.add(new GameRateDetails.Team(List.of(stats)));
            } else {
                teamsByIndex.computeIfAbsent(stats.teamIndex(), _ -> new ArrayList<>()).add(stats);
            }
        }
        teamsByIndex.values().stream().map(GameRateDetails.Team::new).forEach(teams::add);
        return teams;
    }
}

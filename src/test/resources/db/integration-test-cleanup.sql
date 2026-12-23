-- Every table the test data, the tests or the application writes to. The migrations' own rows (featured mods,
-- validities, leaderboards) are left alone.
SET
FOREIGN_KEY_CHECKS = 0;

DELETE
FROM leaderboard_rating_journal;
DELETE
FROM leaderboard_rating;
DELETE
FROM game_player_stats;
DELETE
FROM game_stats;
DELETE
FROM login;

SET
FOREIGN_KEY_CHECKS = 1;

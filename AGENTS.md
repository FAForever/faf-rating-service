# AGENTS.md

Guidance for AI coding agents working in this repository: what you need to change code safely.

## What this is

`faf-rating-service` is a Quarkus 4 / Java 25 service in the FAF backend. It owns the rating of games: when a game
finishes, it calculates the players' new TrueSkill ratings on the game's leaderboard, adjusts their global rating
after games on other leaderboards, records the changes, and announces them to other services.

It has no state of its own: everything is read from and written to the FAF MariaDB database. It talks to other
services only through RabbitMQ: it consumes the `success.gameResults.create` messages faf-game-service sends for every
finished non-coop game, and publishes a `success.rating.update` message for every rating it changes.

faf-game-service decides whether a game is rated. Before it sends `gameResults.create`, it has written the game's
validity (`game_stats.validity`) and each player's result (`game_player_stats.result`). Only games it left `VALID` are
rated, and its launch and outcome checks (`GameSettings`, `GameResults`) guarantee that a valid game has exactly two
teams of the same size (`MULTI_TEAM` otherwise; FFA players only in a two-player game) and one of these results:
exactly one victorious team, both teams drawn, or both teams defeated. This service relies on the team checks, and
checks the results again (`RatingService.hasKnownResult`).

## Commands

Use the Gradle wrapper (`./gradlew` on POSIX, `.\gradlew.bat` on Windows).

| Task                                    | Command                                                                     |
|:----------------------------------------|:----------------------------------------------------------------------------|
| Compile (runs Error Prone and NullAway) | `./gradlew compileJava compileTestJava`                                     |
| Run all tests                           | `./gradlew test`                                                            |
| Run one test class                      | `./gradlew test --tests 'com.faforever.server.rating.RatingServiceTest'`    |
| Skip the integration tests (no Docker)  | `./gradlew test -PskipIntegrationTests`                                     |
| Full build                              | `./gradlew build`                                                           |
| Dev mode                                | `./gradlew quarkusDev` (needs MariaDB and RabbitMQ, see `application.yml`)  |

Dev Services are disabled (`quarkus.devservices.enabled: false`), so dev mode connects to the database and broker
configured by the `DATABASE_*` and `RABBITMQ_*` environment variables, by default on `localhost` (for example from the
FAForever gitops-stack Tilt setup). `./gradlew quarkusDev -Dquarkus.profile=dev,devservices` uses Dev Services
containers instead.

## Layout

All code is in `src/main/java/com/faforever/server/`:

- `rating/`: the core of the service.
    - `RatingHandler` consumes `game-results-create`. It skips games that aren't `VALID` in the database, looks up the
      message's leaderboard (`rating_type`), loads the game's teams and hands them to `RatingService`. It is
      `@Blocking` (ordered), not `@RunOnVirtualThread`, and the queue has a single active consumer, so games are rated
      one at a time across all instances. `RatingService` loads ratings, changes them in memory and saves them without
      a lock, so rating two games of the same player at once would lose an update; keep it that way.
    - `RatingHandlerRepository` checks a game's validity, loads `game_player_stats` rows as `GamePlayerStats`, and
      groups them into teams by team index, each player in `FFA_TEAM` (team 1) forming a team of their own. Leaderboards
      are cached (`@CacheResult`, cache `leaderboard`) as `Leaderboard` records with their initializer chain.
    - `RatingService` rates one game. `rate` checks the results, loads the players' ratings, has `calculate` work out
      the changes (it neither saves nor sends; `applyRating` makes each change), then saves them and sends the
      updates:
        - It checks the results with `hasKnownResult`, a copy of faf-game-service's `UNKNOWN_RESULT` rules in
          `GameResults.computeOutcomeValidity`. A game whose results don't decide it (more than one victorious team, an
          unknown result without exactly one victorious team, or a draw that not every team claims) is marked
          `UNKNOWN_RESULT` in `game_stats` and not rated. Keep the two in step. `GameRateDetails.Team.outcome()`, like
          faf-game-service, counts `MUTUAL_DRAW` as a draw and `CONFLICTING` as unknown.
        - It resolves the outcome once: the team with a `VICTORY` result wins and the others lose; with no victorious
          team, every team drew.
        - A player's current rating is their rating on the leaderboard, else the first rating along the leaderboard's
          initializer chain, with its deviation raised by 150 up to 250 (left alone if already above 250), else the
          initial rating.
        - New ratings come from `TwoTeamTrueSkillService`. Each changes the `LeaderboardRatingEntity` (creating it for a
          player who had none), adds a `LeaderboardRatingJournalEntity` (`leaderboard_rating_journal`, referring to the
          player's `game_player_stats` row) and a `RatingUpdate`.
        - For a game on any leaderboard but `global` (`GLOBAL_LEADERBOARD`, id 1), it adjusts each player's global
          rating: it rates the game again with that player's global
          rating in place of their leaderboard rating, and keeps the result only if their leaderboard rating isn't
          below their global rating, and the global rating's displayed value (`mean - 3 * deviation`) goes up and stays
          at or below `faf.rating.adjustment-max-rating`. Adjustments only go up, so players can't lower their global
          rating by losing on another leaderboard.
        - It saves every rating and journal entry in one call, then sends the `RatingUpdate`s.
    - `TwoTeamTrueSkillService` wraps jskills' `TwoTeamTrueSkillCalculator`, with the settings in `TrueSkillProperties`.
      It rejects anything but two teams and returns the new rating of each player by id. It keeps no state.
    - `RatingServiceRepository` loads and saves leaderboard ratings and journal entries.
    - `dto/`: `GameRateDetails` (game, leaderboard and teams; `Team.outcome()` is the team's own result, before
      `RatingService` resolves the game), `GamePlayerStats`, `Leaderboard`, `PlayerRating`.
- `config/`: `TrueSkillProperties`, the `@ConfigMapping` of `faf.rating.trueskill`.
- `message/service/`: messages exchanged with other services: `GameResultsCreate` (in; only `game_id` and
  `rating_type` are read) and `RatingUpdate` (out).
- `message/utility/`: `JsonConverter`, which converts incoming JSON payloads with the application's `JsonMapper`.
- `jackson/`: `JacksonCustomizer` (snake_case naming, case-insensitive enums and values).
- `interceptor/message/`: SmallRye outgoing interceptors that set RabbitMQ metadata (`RatingUpdateOutgoingInterceptor`
  makes rating updates persistent), with reusable bases in `util/`.
- `interceptor/cdi/`: the MDC logging interceptor (`@MDCPopulated`).
- `domain/`: Hibernate entities mapped onto the existing FAF database schema. `GameOutcome` holds every value of
  `game_player_stats.result`, including `CONFLICTING` and `MUTUAL_DRAW`, which faf-game-service doesn't write but older
  rows can hold.
- `flyway/`: `SchemaVersionVerifier`, which refuses to start when the database schema is older than
  `faf.minimum-database-version`.
- `time/`: `InstantProducer`. Inject `InstantSource` instead of calling `Instant.now()` so tests can control time.
- `src/main/resources/application.yml`: all runtime config, RabbitMQ channel definitions, caches and profiles.

Tests are in `src/test/java/com/faforever/server/`, in the same package as the class under test. `testutil/` has
`DtoCreator` (test DTOs)

## Code conventions

- **Null safety is a compile error.** NullAway runs in JSpecify mode with `onlyNullMarked`. There is no
  `module-info.java`: every package has a `package-info.java` annotated `@NullMarked`, so add one to each new package,
  main or test. Mark nullable fields, parameters and returns with `org.jspecify.annotations.Nullable` (for nested
  types: `Outer.@Nullable Inner`).
- **Dependencies** go in `gradle/libs.versions.toml`, then `build.gradle.kts`. Leave out the version for anything the
  Quarkus BOM manages. Renovate handles version bumps.
- **Modern Java 25.** Use records, sealed types, pattern matching, unnamed variables (`_`), `ScopedValue` and stream
  gatherers. Write doc comments as Markdown `///` comments (`[Type]`, `[#method]`, `` `code` ``), not `/** */`.
- **Comments.** Keep them minimal. Don't restate what the code or a name already says. Comment to explain why: the
  reason behind complicated logic, a contract callers rely on (locks held, ordering, what a return value means), or a
  library's or the game's behaviour that the code depends on and that isn't obvious from it.
- **Lombok.** Use `@Slf4j`. `lombok.config` renames the logger field to `LOG`, so log with `LOG.info(...)`.
- **CDI.** Prefer constructor injection and `final` fields. Use `@Produces` methods for shared objects (see
  `InstantProducer`).
- **Persistence.** Repositories are Jakarta Data interfaces (`@Repository`, implemented by `quarkus-data-processor`).
  The database schema belongs to [faf-db](https://github.com/FAForever/db) (`faforever/faf-db-migrations`); this
  service has no migrations and Hibernate must not manage the schema. If you need a newer schema, raise
  `faf.minimum-database-version`: `FafDbMigrationResource` migrates the test database with the
  `faforever/faf-db-migrations:v<version>` image for that setting, so the tests follow it. Lookups that rarely change
  are cached with `@CacheResult` (caches configured under `quarkus.cache` in `application.yml`).
- **Jackson 3** (`tools.jackson.*` packages, not `com.fasterxml.jackson.databind`; annotations are still
  `com.fasterxml.jackson.annotation`). Service messages are snake_case JSON.
- **Configuration.** Settings are read with `@ConfigProperty`, or a `@ConfigMapping` for a group (`TrueSkillProperties`).
  Add new `faf.*` settings to `application.yml` with an environment variable and default (`${ENV_VAR:default}`). The
  rating settings are under `faf.rating` (`adjustment-max-rating`, and the TrueSkill parameters under `trueskill`).
  Changing the TrueSkill defaults changes every future rating, so treat them as fixed. Exchange names, the instance id and the routing keys live under `reference.faf`
  (`reference.faf.lobby-exchange`, `reference.faf.instance-id`, `reference.faf.routing-key.*`, one key per channel), so
  channels reference them from one place. Change a routing key there, not in the channel definition.
- **Metrics.** Meter names use the `faf.` prefix.

## Testing conventions

- For a single bean, use `@QuarkusComponentTest` with `@InjectMock` for collaborators and `@TestConfigProperty` for
  config.
    - Component tests run without the messaging extension, which is what makes `@Channel` a qualifier, so mock an
      emitter without it (`@InjectMock Emitter<RatingUpdate> emitter`).
    - `RatingServiceTest` mocks `TwoTeamTrueSkillService` and stubs its result only for the exact current ratings a test
      expects (`givenNewRatings`), so the tests pin both the ratings `RatingService` passes in and what it does with
      the results. `TwoTeamTrueSkillServiceTest` covers the TrueSkill results themselves.
- The scheduler is disabled in the `%test` profile.
- For behaviour across RabbitMQ and the database, write a `@QuarkusTest` in the `integration` package: annotate it with
  `@WithTestResource(FafDbMigrationResource.class)` and extend `IntegrationTestBase` (Dev Services provide MariaDB and
  RabbitMQ; Quarkus starts once for all classes).
    - Each test starts from `src/test/resources/db/integration-test-data.sql` (keep it minimal; fixed IDs at the top:
      three players with a global rating and one without any) and ends with `integration-test-cleanup.sql`. When the
      test data or the application writes to a new table, add it to the cleanup script. The leaderboards (`global`,
      `ladder_1v1` without an initializer, `tmm_2v2` initialized from `global`) come from the migrations.
    - Insert a test's games with `testDatabase.insertGame` (or `finishGame`, which also publishes the game's
      `gameResults.create` as faf-game-service does), each with a fresh `newGameId()`, and read the results back with
      `testDatabase.rating`, `journal` and `validity`. The database stores ratings as `FLOAT`, so compare them with
      the messages' doubles within a tolerance.
    - Drive the app from the outside with `RabbitMQTestClient` (its channels are in the `%test` profile) and pick
      messages by routing key; `next` drops every message before the match, so take messages in the order they are
      sent (`ratingUpdates(gameId, count)` collects a game's updates). A game's updates are sent after its ratings are
      saved, and games are rated one at a time, so to show a game wasn't rated, publish a valid game after it and
      check the first update is the valid game's. Use `eventually()` rather than sleeping.
    - `RatingHandlerIntegrationTest` covers rating behaviour end to end, `MessageRoutingIntegrationTest` the routing
      key and message properties, and `ServiceContractIntegrationTest` pins the `RatingUpdate` JSON other services
      see; add a case there for a new or changed message.
- Use JUnit 5, Mockito, Hamcrest and JSONAssert. The Mockito inline agent is attached by `build.gradle.kts`.

## Things to keep in sync

- **RabbitMQ channels:** `application.yml` is the source of truth for exchanges, queues and routing keys. Channel names
  in `@Incoming`, `@Outgoing`, `@Channel` and the interceptors' `@Identifier` must match the channel keys there.
  `game-results-create` reads the durable, shared queue `rating.results.create.shared` with a single active consumer;
  keep it that way, so games are rated in order and only once.
- **Service messages:** `GameResultsCreate` is sent by faf-game-service, and `RatingUpdate` is read by other services.
  When you change either, coordinate the change with the service on the other side, and update
  `ServiceContractIntegrationTest`.
- **Game validity:** this service relies on faf-game-service's validity rules (`GameSettings`, `GameResults`) to decide
  which games reach it and what their results can be. `RatingService.hasKnownResult` duplicates the `UNKNOWN_RESULT`
  rules of `GameResults.computeOutcomeValidity`; change both together. When the rules change, check `RatingService`
  still handles every result a valid game can have.

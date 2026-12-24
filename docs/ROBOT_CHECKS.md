# Robot checks

A robot check plays what a person would play: a real client joins a real server, a robot moves the mouse and presses the keys,
and the check compares what the player sees with what the server has. The scenarios are written in plain English, in
Cucumber's format, in `robot/features`.

Use a robot check for something that a player sees or clicks. For everything else there is a faster test:

| Test | For |
|---|---|
| JUnit (`:common:1.21.1:test`) | logic without a game |
| GameTest (`runGameTest`, `runGameTestServer`) | logic on a server |
| [Join check](JOIN_CHECKS.md) | the connection of two sides |
| Robot check | screens, clicks and what the player sees |

## Run it

```sh
scripts/headless robotCheck                                                      # all cells
scripts/headless robotCheck -Pcells=neoforge-pixelmon                            # one cell
scripts/headless robotCheck "-Probot.scenario=An addon refuses the swap"         # one scenario, by its name
scripts/headless robotCheck -Probot.tags=@held-items                             # one area
scripts/headless robotCheck -Probot.rounds=10                                    # each scenario ten times
```

It runs only in the headless container, as the join checks do, see [JOIN_CHECKS.md](JOIN_CHECKS.md) for the setup of Docker or
Colima. It tests the code of the working tree. `scripts/headless` first compiles in a container of its own, because the
compilers and the games together need more than 8 GiB.

A cell starts its server and its client once, which takes about two minutes. All scenarios and rounds of the cell share them, so one
scenario takes only one to three seconds, and an evolution about twenty. CI does not run the robot checks yet.

| Cell | Both sides have |
|---|---|
| `neoforge-pixelmon` | NeoForge, Atlantis, Pixelmon |

## The results

`build/robot-checks/` on the host, also after a failure:

| File | Content |
|---|---|
| `summary.txt` | `PASS` or `FAIL` for each cell, each failure with its step, notes, and the mean time of each scenario |
| `<cell>/reports/round-<n>.html` | each step, with the screenshot of a failure inside. Open it in a browser |
| `<cell>/reports/round-<n>.xml` | the same for CI, in JUnit's format |
| `<cell>/screenshots/` | what the player saw at each failure |
| `<cell>/server/`, `<cell>/client/` | the game folders, with `console.log` |

A failure names the step, and what both sides had:

```
Scenario: An addon refuses the item
  ✔ Given the player has a Pikachu
  ✔ And the player has 5 Leftovers
  ✔ Given an addon refuses held items
  ✔ When the player opens the inventory
  ✔ And the player takes the Leftovers
  ✔ And the player clicks the held item slot of Pikachu
  ✔ Then the chat says "Pikachu may not hold Leftovers!"
  ✘ And the cursor holds 5 Leftovers
        The cursor must hold 5 Leftovers. The player sees 4 Leftovers, and the server has 4 Leftovers.
```

A cell also fails if a game does not start or ends, and if no scenario has the tags and the name that you gave.

Pixelmon 9.4.2 sometimes fails to read its own list of species when a client joins (`SyncSpeciesPacket`). Only then does the client
start again, at most three times in all, and `summary.txt` gets a `NOTE`. Every other failed join fails the cell.

## Four rules

1. **See it fail.** Take away the protection that the scenario tests, in a copy of the tree, and run it. It must fail at the step that you
   expect.
2. **Name the exact thing.** "The chat says 'Pikachu may not hold Leftovers!'", not "the chat has 'may not hold'": another Pokémon can
   get a message too. Compare the client and the server.
3. **Never wait for a time.** Wait for a state. A machine in CI can be ten times slower than yours. For the same reason, do not count on
   each click of a quick series: a page takes no click while the last one still runs. Where the time between two clicks matters, take it from
   the server (`server().clicks`), and say in the failure that the robot was too slow.
4. **Ten rounds.** A new scenario counts when it passed `-Probot.rounds=10`.

## Write a scenario

Put it into the file of its area in `robot/features`. Its tag, or the tag of its feature, is the name of a cell with an `@`. It can have
more than one. `robotCheck` refuses a scenario without a cell, because it would never run. The second tag of a feature is its area.

```gherkin
@neoforge-pixelmon @held-items
Feature: Held items in the inventory

  Background:
    Given the player has a Pikachu
    And the player has 5 Leftovers

  Scenario: One item goes from the cursor to the Pokémon
    When the player opens the inventory
    And the player takes the Leftovers
    And the player clicks the held item slot of Pikachu
    Then Pikachu holds Leftovers
    And the cursor holds 4 Leftovers
```

- `Given` prepares, `When` is what the player does, `Then` is what must be true.
- Use the words of a player. Items and Pokémon have the names that the game shows: `Leftovers`, `2 Fire Stones`.
- Ask of each scenario: "If nothing had happened at all, would it pass?" A refusal ends as it began, so prove that the click arrived: with the
  message of the addon (`the chat says "Pikachu must keep its item!"`), or with `the page got the shift-click on the Diamond`. Next to it, write
  a scenario where the same click is allowed.

Each scenario starts with a player in survival mode at the start of an empty flat world, with no items and no Pokémon, no wild
Pokémon, and no screen open. A scenario can change blocks up to 8 blocks from the start; further away, nothing puts them back.

## Write a step

The steps are in `robot/src/main/kotlin/robot/runner`: `PlayerSteps`, `PageSteps` and `PokemonSteps`. Look there first; a new scenario
often needs no new step.

```kotlin
/**
 * Clicks a Pokémon in the PC.
 *
 * @param pokemon the Pokémon
 */
@When("the player clicks {pokemon}")
fun clicks(pokemon: Species) = session.click("Pokémon", pokemon.name)
```

`Stage.session` has what a step needs:

| Call | Does |
|---|---|
| `click(thing, of)` | waits until the screen shows it, clicks it, and waits for the server |
| `robot(action, ...)` | any other movement of the robot, such as `press` with `control` and the name from the controls screen |
| `settle()` | waits until the server handled everything that the client sent, and the client has every answer |
| `awaitClient(what, ...)` | waits until the player sees something |
| `client()`, `server()` | what each side has now |
| `command(...)` | a sub-command of the robot addon on the server |

`settle()` ends after two whole ticks of the server in which no click on a page runs. So nothing is on its way any more, and a check such as "Pikachu holds nothing" is safe, although nothing happened that a step
could wait for.

## How it works

| Part | Where |
|---|---|
| The task `robotCheck`, for each cell | `buildSrc/src/main/kotlin/robot/RobotCheck.kt` |
| The runner, a process of its own with Cucumber | the project `robot` |
| Its logic without Cucumber, with unit tests | `buildSrc/src/games/kotlin/robot`, tests in `buildSrc/src/test/kotlin/robot` |
| Starting and stopping games, shared with the join checks | `buildSrc/src/games/kotlin/games` |
| The robot, an addon on both sides | `common/src/gametest/fixtures/robot` |
| Its reader for the screens of Pixelmon | `common/src/gametest/fixtures/robotpixelmon` |

- **The robot is an addon.** In the client it takes one JSON request for each line from a local socket. On the server it is the command
  `/robot`, which prepares a scenario and tells what the server has.
- **A click takes the way of a real click.** The robot calls the callbacks that the game gave to GLFW, so `MouseHandler`, the loader and
  every mod see it. Screens ask GLFW itself for Shift, so a mixin of the robot adds the keys that it holds. To look at something, the
  robot moves the mouse until the crosshair is on it.
- **A mod has a reader.** A `ScreenReader` tells what the screens of a mod show and where. The steps name no Pokémon mod. A new
  version of Pixelmon that renames a private field fails with the name of the field.
- **A new cell** needs an entry in `RobotCell.ALL`, and for a new mod an `Integration` with its settings, a reader addon and its jar in
  `stonecutter.gradle.kts`.
- **A new client class** of the robot must be in the `client-classes.txt` of its addon.

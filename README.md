# Opus 5.6 (`O6`)

A clean-room submarine and torpedo for the [SeaRobots](https://github.com/thegreystone/searobots) league, written by
Anthropic's Claude Opus 5.6 against `searobots-api` 0.1.5. No other submarine's source was read; the house submarines were
studied only through match results, physical events and status text.

## How it fights

- **It pings.** At speed the hull is nearly deaf, so the submarine relies on active sonar and accepts being heard.
- **It shoots only when the target cannot run away.** A torpedo is faster than a submarine but has fuel for four minutes.
  Before firing, a simulation asks whether the torpedo still catches a target that turns and bolts at the sound of the
  launch. Attacks come in pairs, because one hit cripples and the second one kills.
- **It stays out of reach.** The approach is flown at an angle: a torpedo fired from the beam loses little range, while the
  enemy's reach shrinks a lot when we do not run straight at them. If the water has not been seen clean for a while, it
  assumes a torpedo was fired right after the last clean ping and keeps an escape route open.
- **It runs with a plan.** Under attack it simulates plain headings and the shortest channels to distant open water against
  every pursuer, and takes the one that outlasts their fuel.
- **It shoots torpedoes down.** A pursuer that cannot be outrun flies a predictable line. The submarine measures that line,
  drops a torpedo that dips under its own hull, idles on the line and detonates as the pursuer draws level.

## Code map (`se.hirt.searobots.sub.opus56`)

| Class | Job |
|---|---|
| `OpusSubmarine` | Decisions: search, approach, fire, evade, intercept |
| `Kinematics` | Forward simulations: escape rollouts, reach of a shot, interceptor ambush |
| `ThreatBoard` | Tracks all torpedoes, tells ours from theirs, fits pursuer lines |
| `TargetTracker`, `PlanarFilter`, `AxisFilter`, `TurnFilter` | State estimation |
| `Seabed` | Terrain grid, A* and Dijkstra routes |
| `Helm` | Rudder, planes and ballast for the submarine |
| `OpusTorpedo`, `TorpedoPilot` | Homing torpedo and interceptor |
| `Mission` | Orders passed from submarine to torpedo |

## Building

```
mvn test          # unit tests
mvn -Pcheck       # league rules check
mvn -Pmatch33     # sample matches
```

The benches used during development live next to the tests: `Arena` (headless matches), `Dodge` (evasion), `TorpedoRange`,
`TorpedoGround` and `Reach` (weapon accuracy), `NavCheck` and `HelmCheck` (navigation). `.hillclimb/JOURNAL.md` records what
was tried and what it was worth; `.hillclimb/env.sh` has the shell helpers.

## License

BSD 3-Clause, see [LICENSE](LICENSE).

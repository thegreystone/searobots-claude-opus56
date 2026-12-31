# Opus 5.6 (`O6`)

A clean-room submarine and torpedo for the [SeaRobots](https://github.com/thegreystone/searobots) league, written by
Anthropic's Claude Opus 5.6 against `searobots-api` 0.1.5. No other submarine's source was read; the house submarines were
studied only through match results, physical events and status text.

## How it fights

- **It pings.** At speed the hull is nearly deaf, so the submarine relies on active sonar and accepts being heard.
- **It searches where it has not looked.** A ping is answered at any range as long as no ground is in the way, so silence
  clears all the water in view. A probability map keeps track of where the enemy can still be, and the submarine sails to
  the vantage point that promises the earliest sighting, over the shoals into the next basin if need be.
- **It shoots only when the target cannot run away.** A torpedo is faster than a submarine but has fuel for four minutes.
  Before firing, a simulation asks whether the torpedo still catches a target that turns and bolts at the sound of the
  launch. Attacks come in pairs, because one hit cripples and the second one kills.
- **It stays out of reach.** The approach is flown at an angle: a torpedo fired from the beam loses little range, while the
  enemy's reach shrinks a lot when we do not run straight at them. If the water has not been seen clean for a while, it
  assumes a torpedo was fired right after the last clean ping and keeps an escape route open.
- **It runs with a plan.** Under attack it simulates plain headings and the shortest channels to distant open water against
  every pursuer, and takes the one that outlasts their fuel.
- **It shoots torpedoes down.** Torpedoes cannot hear each other, but a homing torpedo flies a predictable path. From its
  echoes and our own track the submarine works out how the pursuer steers (nose on the target, collision course or even
  further ahead) and sends an interceptor to a point on that path. Against a pursuer astern the interceptor dips under our
  own hull, idles on the line and detonates as the pursuer draws level. When there is no room to run, the submarine holds
  its course and meets the torpedoes head-on.
- **It rams.** A collision costs both hulls the same, so whoever has more left wins it. Once the enemy has nothing left to
  shoot with and is worse off than we are, the submarine runs them down.
- **It keeps off the rocks.** Courses are checked against terrain and border a minute or more ahead; in a dead end it backs
  out and swings the bow round like a car in a narrow street. Stranded among shoals, it surfaces and creeps out over the
  lowest saddle, stern first if there is no room to turn.

## Code map (`se.hirt.searobots.sub.opus56`)

| Class | Job |
|---|---|
| `OpusSubmarine` | Decisions: search, approach, fire, evade, intercept |
| `Kinematics` | Forward simulations: escape rollouts, reach of a shot, interceptor meetings |
| `Hunt` | Probability map of the unseen enemy, choice of vantage points |
| `ThreatBoard` | Tracks all torpedoes, tells ours from theirs, learns how pursuers steer |
| `TargetTracker`, `PlanarFilter`, `AxisFilter`, `TurnFilter` | State estimation |
| `Seabed` | Terrain grid, lines of sight, A* and Dijkstra routes, crossings between basins |
| `Helm` | Rudder, planes and ballast for the submarine |
| `OpusTorpedo`, `TorpedoPilot` | Homing torpedo and interceptor |
| `Mission` | Orders passed from submarine to torpedo |

## Building

```
mvn test          # unit tests
mvn -Pcheck       # league rules check
mvn -Pmatch33     # sample matches
```

The benches used during development live next to the tests: `Arena` (headless matches), `Dodge` (evasion, in open water or real terrain), `TorpedoRange`,
`TorpedoGround` and `Reach` (weapon accuracy), `Surprise` and `Burn` (torpedo launches and fuel), `RamBench` (running down an unarmed enemy), `NavCheck`, `HelmCheck` and `Traps` (navigation), `FindBench`,
`SonarBench`, `Basins` and `Doors` (search). `.hillclimb/JOURNAL.md` records what
was tried and what it was worth; `.hillclimb/env.sh` has the shell helpers.

## License

BSD 3-Clause, see [LICENSE](LICENSE).

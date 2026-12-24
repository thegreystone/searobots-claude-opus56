# Hill-climb journal (clean-room)

Observe house subs only through results, physical events and status text.
Dev loop: `. .hillclimb/env.sh; build v7; arena v7 --b gemini --games 24 --seed 1 --minutes 45` (output target/out/v7.txt,
logs target/logs/v7). `variant v7 tag ... --set FIELD=value` runs a tunable. `run v7 Arena --a Probe --b gemini --games 24
--seed 1 --game 8` writes own-sensor trace to target/probe.txt. Benches: TorpedoRange, TorpedoGround, Reach, Zones, Dodge,
NavCheck, Chart. codex is easy, claude is slow (CPU), gemini is the hard one.

## Engine facts that drive the design
- 5 m fuse => 972-992 damage: one hit cripples, needs a second (any damage) to kill.
- Torpedo yaw lag 10 s, sub yaw lag 30 s. Fins stall beyond 0.667 (torp) / 0.556 (sub) deflection.
- Torpedo 23 m/s for 240 s vs sub 15 m/s: tail chase works only from < ~1900 m.
- Torpedo sonar never reports other torpedoes; it does report the launching sub.
- One ping removes the engine TMA range bias for as long as the contact is held.

## Log
- v0 (seed 1, 24 games each): claude 19-1-4, codex 19-0-5, gemini 6-8-10. Mostly MUTUAL.
- v1b (seed 1): gemini 4-7-13, codex 22-0-2, claude 17-0-2 (partial).
- Two-leg evasion planner (v2): no better, 3-11-10. Channels wind too much for two straight legs.
- Torpedo fins dithered on ping noise: 21.4 m/s instead of 23. "Calm" steering gave +350 m reach. Biggest single win.
- Turn-aware target filter (EKF with turn rate): SPIRAL evader 12% -> 40-90% crippled.
- Torpedoes flew into islands: sideways detours, launch check with realistic climb (gain ~0.0004 s^2 m).
- catchTime model calibrated against real shots (rms 9.5 s). Reach of a perfect shot on a perfect bolter: nose-on target
  2770 m, beam 2140 m, fleeing 1920 m; shooting from the beam costs only 250 m. So approach at an angle and shoot sideways.
- Escape planner over Dijkstra routes (v3) looked terrible (3-18-3) because the pursuit model led targets wrongly head-on and
  produced fake dodges. Exact intercept lead fixed it (v4: 6-9-9).
- A 180 degree turn at 15 m/s needs ~800 m of room (30 s yaw lag); at 4-5 m/s ~40% less for ~10 s more.
- Launch detection was 14-116 s late whenever an island hid the shooter. Fix: "phantom" torpedo assumed fired right after the
  last clean ping (WARY/RESET states).
- Own torpedoes were booked as hostile when fired during evasion; now dead-reckoned from launch.
- WORK_DEPTH -160 instead of -280: no gain (4-10-10 vs 7-10-7, v5).

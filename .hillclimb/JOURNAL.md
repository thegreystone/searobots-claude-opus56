# Hill-climb journal (clean-room)

Observe house subs only through results, physical events and status text.
Dev loop: `. .hillclimb/env.sh; build; run se.hirt.searobots.sub.opus56.Arena --games 24 --seed 1 --minutes 60 --logs $SR/target/logs/x`
Torpedo range: `run se.hirt.searobots.sub.opus56.TorpedoRange 24 [salvo]`

## Engine facts that drive the design
- 5 m fuse => 972-992 damage: one hit cripples, needs a second (any damage) to kill.
- Torpedo yaw lag 10 s, sub yaw lag 30 s. Fins stall beyond 0.667 (torp) / 0.556 (sub) deflection.
- Torpedo 23 m/s for 240 s vs sub 15 m/s: tail chase works only from < ~1900 m.
- Torpedo sonar never reports other torpedoes; it does report the launching sub.
- One ping removes the engine TMA range bias for as long as the contact is held.

## Log
- v0 (seed 1, 24 games each): claude 19-1-4, codex 19-0-5, gemini 6-8-10. Mostly MUTUAL.

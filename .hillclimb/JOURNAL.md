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
- v6 (phantom + dead reckoning, 45 min cap): 7-4-13, mostly timeouts. Matches need the full 120 min.
- Interceptors (v7, 120 min): gemini 15-6-2. Dodge bench, pair fired at 1600-3000 m: alive 0% -> 75-100%. Below ~1000 m they
  cannot help (no time to drop back). Lessons: a U-turn takes too long, so idle on the pursuer's line and be overtaken; dip 28 m
  under the own hull first; measure the line only while running straight; depth difference shrinks with range (constant slope);
  pursuers without full lead fly a curve ("bend"); own depth changes over rising ground must be predicted (depthIn).
- v7 losses: ran over the border because the rollout ended when the pursuer's fuel did (now roomToTurn at the end);
  interceptor blew up beside the own sub after it slowed down (hold course while one is out, interceptor pings for clearance);
  interceptor fired too late because the plan never offered a straight leg at 340-620 m (Escape.ambush bonus).
- v10: gemini 16-5-3. Interceptors missed ~65 m along the pursuer's path: the fitted speed drifted to 23.8 m/s because the
  direction correction added to it. Pin the speed to 22.8 (v11) and wait until the meeting point is certain ("doubt").
- v11: 18-3-3, two of the losses were leaving the arena while holding course for an interceptor -> canHold/wayOut (v12).
- Escape plans collapsed when the depth keeper was centimetres short of the 24 m clearance: every heading "hit ground in 9 s".
  Hard limit 11 m in rollouts, 24 m stays the comfort margin (v14). Also keep the last torpedoes for interceptors instead of
  firing them all when doomed. v14 gemini, seed 1, first 21 games: 20-0-1.
- v14 final: gemini seed 1 23-0-1, seed 2 17-3-4, seed 5 (48 games) 40-5-3. 24 games have a noise of +-2 wins: compare on 48.
- CPU: v14 peaked at 18 s of the 30 s allowance. Trig-free rollouts, re-judging the known plan first and `pace()` (v15) bring
  a 2 h match to 5-12 s.
- Head-on interceptors (MEET, v16+): when there is no way out, hold course (STAND) and shoot the torpedoes down in front.
  Duel bench `-Dsurprise=true -Dwait=500 -Daspect=60`: must commit at once; a sub that starts to turn first is lost. Gate is
  plan.time < 130 and range < 1850 (v21); 75/1650 was too late (v19), unlimited range costs games that running would win.
- Interceptors must pass their own sub at a different depth (passZ) and the sub must keep depth while one is out.
- Border beats ground in badness: leaving is a forfeit even when the enemy is dead.
- Boxed in while cruising (forfeit): go ASTERN (reverse thrust, 3 m/s) until there is room to turn (v21).
- v21 gemini seed 5: 43-3-2 (v17: 41-3-4).
- Torpedoes that misjudge time to impact aim further ahead than a collision course. Habit fit: run lead factors 0..2.5
  backwards through the last echoes (6 s memory) and keep the best (v22). "fast" bench torpedo: misses 51-74 m -> 36 m.
- Slow interceptors sag ~8 m below the ordered depth; aim 7 m higher (v23). Duel bench alive % 1200/1500/1800 m:
  opus 96/100/100, fast 65/18/31 (v21: 81/100/100 and 34/3/15).
- v22 seed 5, league CPU limits: gemini 42-4-2, codex 27-1-4, claude 31-0-1.
- v22 looked fine (100-5-7 of 112) but sat still 20% of the time: in shallow water its own position counted as "blocked", so
  every course and the way back did too. Always check `share.py` (time per status), not only the score.
- v24-v25: slow turn first, else three-point turn (rudder works astern, 1.2 deg/s at 2.5 m/s), ends when a course is clear.
  Crippled pursuers are simulated at their measured speed (`pace`). v25 seed 5: 104-1-7.
- "EVADE 1" = every course looks equally hopeless = sub runs straight on, out of the arena. Three causes, all fixed:
  rollouts ended with the pursuer's fuel (now at least 60 s), shoals we could climb over counted as contact, and above all
  PHANTOM torpedoes: echoes/noise of our own idling interceptors booked as hostile and "chasing" us from 0-50 m away.
  Now unconfirmed tracks next to us are dropped (and un-counted, they also made us believe the enemy was out of ammo).
- Leaving the arena is scored far below a torpedo hit (hit first, 28 hp left, still a win if the enemy is dead).
- v28 seeds 5+6, league CPU limits: gemini 41-2-5 / 42-1-3 (2 running), codex 31-0-1 / 30-0-2, claude 32-0-0 / 32-0-0. No forfeits.
- Duel bench by angle (`angles.sh`, opus pair): 93-100% alive everywhere except 1200 m at 60 deg off the bow (0%):
  too close to run, too oblique to meet head-on.
- v29: STAND often never fired because the uncertainty limit was only met once the geometry was gone. Combine errors as root sum
  square, looser limit when the next ping would be too late, learn the steering habit from every enemy torpedo. House seeds
  5+6: 211-3-10 of 224 (v28 209-3-12).
- Self-play as opponent (`rival.sh`, `versus.sh`): v28 vs itself 36-37-55 of 128 (no side bias). v31/v32 vs v28 are even within
  noise. Long opening shots (2500 m+) hit 35-57% against house subs but only 7-14% against ourselves. Demanding a shorter chase
  after each failed salvo did not help (removed).
- BENCH TRAP: `new Random(seed)` with consecutive seeds gives nearly the same first number. All "random aspect" Dodge numbers
  before v33 were one single angle (28 deg off the bow for -Daspect=60, 83 deg for 180). Fixed.
- Terrain bench (`terrain.sh`, real worlds, random spots): open-water benches are saturated, this one is not. Mean alive over
  1300/1700/2100/2500 m, opus/fast torpedoes: v28 73/87, v32 80/85, v34 81/86.
- v33: fit the pursuer against our own recorded track, so no 10 s straight run is needed before the shot. Kill rate per
  interceptor in terrain 45% -> 65%. v34: with that, looser limits (expected miss 50/45 m, only 60% of the time straight).
- `mvn -Pcheck verify` silently skips the rules check; run plain `mvn -Pcheck`. env.sh breaks mvn (MSYS path setting).
- v35 (= v36 in play) house seeds 5+6: 208-4-12, level with v28. Seed 10: 104-0-8.
- Head-to-head against v28, clean runs only: v35 seeds 8+9 29-42-57; v36 seeds 11-14 95-56-105; v36 seeds 8+9 AGAIN 40-37-51;
  v37 seeds 15-18 80-64-112. All 768 games 244-199-325. The same seeds scored 11 wins apart, so 128 games decide nothing;
  use 512+ before blaming a change.
- RUN TRAP: a relaunched batch wrote into the folders of a first launch that was still hanging, so the tally had 82 logs for 64
  games. Count the logs per tag, use a fresh tag per launch, and check for leftover java processes.
- v35 gemini seed 10 g48 took 19 s of CPU and sat still for 90 min: stranded in a hollow between shoals, every course "blocked".
  `Strand` bench (rest in random hollows): 5 of 64 got out. WADE (v37/v38): route on the real ground at the surface, manoeuvres
  picked by rollout (back up n seconds, then ahead; or stern first), 93 of 96 out unharmed, the other 3 are walled in.
  A 60 m pit (master seed 15, game 9) still holds the sub; it gives up after losing 120 hp there. `stuck.py` finds such games.
- v38 seeds 10+20+21: 306-5-25, but two won games thrown away by leaving the arena at full health. Cause: rollouts stopped at
  the first expected hit, so with a torpedo close behind no course was seen to end at the border. v39 keeps watching the border
  for 45 s after an expected hit. Bench `Dodge -Dterrain=true -Dedge=true`: left the arena 23 -> 0 of 1200, survival unchanged.
- v39 (final) house seeds 10+20+21+22, league CPU limits: gemini 168-10-14, codex 115-0-13, claude 124-1-3 = 407-11-30 of 448
  (91%), no own forfeits, no strandings, CPU at most 7.1 s. 3 gemini wins are its own CPU overruns; games 12 and 19
  of seed 10 overran at the same time in v35, v38 and v39, so it is those maps, not the load on the machine.
- spar.cmd battle --opponents house --games 17 on v39: 50-0-1 (claude 17-0-0, codex 17-0-0, gemini 16-0-1), CPU at most 6.3 s.

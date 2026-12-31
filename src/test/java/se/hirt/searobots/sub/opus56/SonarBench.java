package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.util.*;
import java.util.concurrent.*;

/** How often pings and listening find another submarine, by range and by how far the ground sticks up in between. */
public final class SonarBench {

	static final int RANGES = 9, WALLS = 5;
	/** Pings sent and answered, [range km][ground above the line of sight: none, up to 0, 30, 100, more]. */
	static final int[][] sent = new int[RANGES][WALLS], found = new int[RANGES][WALLS];
	/** The same for passive listening, once a second: [range][wall]. */
	static final int[][] ears = new int[RANGES][WALLS], heard = new int[RANGES][WALLS];

	static final class Ear implements SubmarineController {
		final OpusSubmarine inner = new OpusSubmarine();
		long ping = -100, echo = -100, noise = -100;

		Ear() {
			inner.holdFire = true;
		}

		public String name() {
			return "ear";
		}

		public TorpedoController createTorpedoController() {
			return inner.createTorpedoController();
		}

		public void onMatchStart(MatchContext c) {
			inner.onMatchStart(c);
		}

		public void onTick(SubmarineInput in, SubmarineOutput out) {
			for (var c : in.activeSonarReturns()) {
				if (c.classification() != SonarContact.Classification.TORPEDO)
					echo = in.tick();
			}
			for (var c : in.sonarContacts()) {
				if (c.classification() != SonarContact.Classification.TORPEDO)
					noise = in.tick();
			}
			var o = (SubmarineOutput) java.lang.reflect.Proxy.newProxyInstance(SonarBench.class.getClassLoader(),
					new Class<?>[] {SubmarineOutput.class}, (p, m, args) -> {
						if (m.getName().equals("activeSonarPing"))
							ping = in.tick();
						return m.invoke(out, args);
					});
			inner.onTick(in, o);
		}
	}

	public static void main(String[] a) throws Exception {
		var rng = new Random(Long.parseLong(a[1]));
		var pool = Executors.newFixedThreadPool(16);
		var real = System.out;
		System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		var all = new ArrayList<Future<?>>();
		for (int g = 0; g < Integer.parseInt(a[0]); g++) {
			long seed = rng.nextLong();
			all.add(pool.submit(() -> play(seed)));
		}
		for (var f : all)
			f.get();
		pool.shutdown();
		real.println("range km | pings answered %(n) for ground above the sight line: <-40 <0 <30 <100 more | heard %(n) likewise");
		for (int r = 0; r < RANGES; r++) {
			real.printf("%d", r);
			for (int w = 0; w < WALLS; w++)
				real.printf("  %3d%%(%d)", 100 * found[r][w] / Math.max(1, sent[r][w]), sent[r][w]);
			real.print("  |");
			for (int w = 0; w < WALLS; w++)
				real.printf("  %3d%%(%d)", 100 * heard[r][w] / Math.max(1, ears[r][w]), ears[r][w]);
			real.println();
		}
	}

	static Void play(long seed) {
		var cfg = MatchConfig.withDefaults(seed).withMatchDurationTicks(60 * 60 * 50);
		var world = Worlds.get(cfg);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		var ear = new Ear[] {new Ear(), new Ear()};
		int[] cell = new int[2];
		long[] at = {-1, -1};
		sim.run(world, List.of(ear[0], ear[1]), List.of(VehicleConfig.submarine(), VehicleConfig.submarine()),
				new SimulationListener() {
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> live) {
						var p = subs.get(0).pose().position();
						var q = subs.get(1).pose().position();
						boolean second = tick % 50 == 0;
						for (int i = 0; i < 2; i++) {
							if (at[i] >= 0 && tick - at[i] == 12) {
								synchronized (sent) {
									sent[cell[i] / WALLS][cell[i] % WALLS]++;
									if (ear[i].echo >= at[i])
										found[cell[i] / WALLS][cell[i] % WALLS]++;
								}
								at[i] = -1;
							}
							boolean pinged = tick - ear[i].ping <= 1 && at[i] < 0;
							if (!pinged && !second)
								continue;
							double len = p.distanceTo(q), wall = -1e9;
							for (double s = 60; s < len - 60; s += 30) {
								double f = s / len;
								wall = Math.max(wall, world.terrain().elevationAt(p.x() + (q.x() - p.x()) * f, p.y() + (q.y() - p.y()) * f)
										- p.z() - (q.z() - p.z()) * f);
							}
							int c = Math.min(RANGES - 1, (int) (len / 1000)) * WALLS + (wall < -40 ? 0 : wall < 0 ? 1 : wall < 30 ? 2 : wall < 100 ? 3 : 4);
							if (pinged) {
								at[i] = tick;
								cell[i] = c;
							}
							if (second) {
								synchronized (sent) {
									ears[c / WALLS][c % WALLS]++;
									if (tick - ear[i].noise <= 50)
										heard[c / WALLS][c % WALLS]++;
								}
							}
						}
					}

					public void onMatchEnd() {
					}
				});
		return null;
	}
}

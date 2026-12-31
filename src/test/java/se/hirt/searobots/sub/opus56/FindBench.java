package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.util.*;
import java.util.concurrent.*;

/** How long we take to find a submarine that loiters around its starting place: games, seed, [FIELD=value]... */
public final class FindBench {

	/** Potters about within a kilometre or so of where it started. */
	static final class Lurker implements SubmarineController {
		private Seabed sea;
		private double[] goal, leg;
		private double hx, hy;
		private long next;
		private final Random rng;

		Lurker(long seed) {
			rng = new Random(seed * 7919);
		}

		public String name() {
			return "lurker";
		}

		public TorpedoController createTorpedoController() {
			return new OpusTorpedo();
		}

		public void onMatchStart(MatchContext c) {
			sea = new Seabed(c.terrain(), c.config().battleArea());
		}

		public void onTick(SubmarineInput in, SubmarineOutput out) {
			var self = in.self();
			Vec3 p = self.pose().position();
			if (goal == null) {
				hx = p.x();
				hy = p.y();
			}
			if (goal == null || Math.hypot(goal[0] - p.x(), goal[1] - p.y()) < 150 || in.tick() > next) {
				next = in.tick() + 20_000;
				for (int i = 0; i < 50; i++) {
					double a = rng.nextDouble() * Geo.TWO_PI, r = 1300 * Math.sqrt(rng.nextDouble());
					goal = new double[] {hx + r * Math.sin(a), hy + r * Math.cos(a)};
					if (sea.peak(goal[0], goal[1]) < -110 && sea.boundary(goal[0], goal[1]) > 400)
						break;
				}
				leg = null;
			}
			if (leg == null || in.tick() % 500 == 0)
				leg = sea.leg(p, goal[0], goal[1]);
			double h = Geo.bearing(p.x(), p.y(), leg[0], leg[1]);
			double top = sea.peakAlong(p.x(), p.y(), p.x() + 300 * Math.sin(self.pose().heading()), p.y() + 300 * Math.cos(self.pose().heading()));
			Helm.steer(self, h, Math.min(-25, Math.max(-200, top + 40)), Kinematics.throttleFor(4, self.surgeSpeed(), self.hp()), true, false, out);
		}
	}

	public static void main(String[] a) throws Exception {
		var rng = new Random(Long.parseLong(a[1]));
		for (int i = 2; i < a.length; i++) {
			String[] kv = a[i].split("=");
			var f = (kv[0].startsWith("H.") ? Hunt.class : OpusSubmarine.class).getDeclaredField(kv[0].replace("H.", ""));
			f.setAccessible(true);
			f.setDouble(null, Double.parseDouble(kv[1]));
		}
		var pool = Executors.newFixedThreadPool(Integer.getInteger("threads", 20));
		var real = System.out;
		System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		var all = new ArrayList<Future<Double>>();
		for (int g = 0; g < Integer.parseInt(a[0]); g++) {
			long seed = rng.nextLong();
			all.add(pool.submit(() -> play(seed)));
		}
		var t = new ArrayList<Double>();
		for (var f : all)
			t.add(f.get());
		pool.shutdown();
		Collections.sort(t);
		int n = t.size();
		real.printf(Locale.ROOT, "%s mean %.0f median %.0f p75 %.0f p90 %.0f p95 %.0f never %d of %d%n", String.join(" ", Arrays.asList(a).subList(2, a.length)),
				t.stream().mapToDouble(x -> x).average().orElse(0), t.get(n / 2), t.get(n * 3 / 4), t.get(n * 9 / 10), t.get(n * 95 / 100),
				t.stream().filter(x -> x >= 5400).count(), n);
	}

	static double play(long seed) {
		var cfg = MatchConfig.withDefaults(seed).withMatchDurationTicks(90 * 60 * 50);
		var world = Worlds.get(cfg);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		var me = new OpusSubmarine();
		me.holdFire = true;
		double[] found = {5400};
		sim.run(world, List.of(me, new Lurker(seed)), List.of(VehicleConfig.submarine(), VehicleConfig.submarine()),
				new SimulationListener() {
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> live) {
						if (found[0] == 5400 && me.target != null && me.target.ranged()) {
							found[0] = tick / 50.0;
							sim.stop();
						}
					}

					public void onMatchEnd() {
					}
				});
		return found[0];
	}
}

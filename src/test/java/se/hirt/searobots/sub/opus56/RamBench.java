package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.util.*;
import java.util.concurrent.*;

/** How well we run down an unarmed enemy: games, seed, their speed (0: rocking to and fro in a tight spot), whether they flee (0/1), [FIELD=value]... */
final class RamBench {
	/** Someone without torpedoes, who wanders about or keeps away from us. */
	static final class Prey implements SubmarineController {
		private final Random rng;
		private final double top;
		private final boolean flee;
		volatile double hx, hy;
		private Seabed sea;
		private double[] goal, leg;
		private long next, nextLeg;

		Prey(long seed, double top, boolean flee) {
			rng = new Random(seed * 31);
			this.top = top;
			this.flee = flee;
		}

		public String name() {
			return "prey";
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
			if (top == 0) {
				double v = in.tick() / 1500 % 2 == 0 ? 2 : -2;
				Helm.steer(self, self.pose().heading() + 0.3, Math.max(-60, Math.min(-12, sea.peak(p.x(), p.y()) + 26)), Geo.clamp(0.5 * (v - self.surgeSpeed()), -1, 1), true, false, out);
				return;
			}
			if (goal == null || Math.hypot(goal[0] - p.x(), goal[1] - p.y()) < 200 || in.tick() > next) {
				next = in.tick() + (flee ? 3000 : 12_000);
				double best = -1e9;
				for (int i = 0; i < 60; i++) {
					double a = rng.nextDouble() * Geo.TWO_PI, r = 600 + 1800 * rng.nextDouble();
					double gx = p.x() + r * Math.sin(a), gy = p.y() + r * Math.cos(a);
					if (sea.peak(gx, gy) > -110 || sea.boundary(gx, gy) < 500 || sea.water(gx, gy) != sea.water(p.x(), p.y()))
						continue;
					double score = flee ? Math.hypot(gx - hx, gy - hy) : rng.nextDouble();
					if (score > best) {
						best = score;
						goal = new double[] {gx, gy};
						leg = null;
					}
				}
				if (goal == null)
					goal = new double[] {0, 0};
			}
			if (leg == null || in.tick() >= nextLeg) {
				nextLeg = in.tick() + 100;
				leg = sea.leg(p, goal[0], goal[1]);
			}
			double h = Geo.bearing(p.x(), p.y(), leg == null ? goal[0] : leg[0], leg == null ? goal[1] : leg[1]);
			double peak = Math.max(sea.peak(p.x(), p.y()), sea.peak(p.x() + 250 * Math.sin(h), p.y() + 250 * Math.cos(h)));
			Helm.steer(self, h, Math.max(-60, Math.min(-20, peak + 40)), Kinematics.throttleFor(top, self.surgeSpeed(), self.hp()), true, false, out);
		}
	}

	record Out(double secs, int hp, int foe, double contact) {
	}

	static java.io.PrintStream trace;

	static Out play(long seed, double speed, boolean flee) {
		var cfg = MatchConfig.withDefaults(seed).withMatchDurationTicks(30 * 3000);
		var w = Worlds.get(cfg);
		var sea = new Seabed(w.terrain(), cfg.battleArea());
		var rnd = new Random(seed);
		double x, y, a, bx, by;
		int n = 0;
		var spot = speed == 0 ? Traps.find(seed, rnd) : null;
		if (speed == 0 && spot == null)
			return null;
		do {
			a = rnd.nextDouble() * Geo.TWO_PI;
			double r = 5500 * Math.sqrt(rnd.nextDouble()), b = rnd.nextDouble() * Geo.TWO_PI;
			x = r * Math.sin(a);
			y = r * Math.cos(a);
			bx = x + 1500 * Math.sin(b);
			by = y + 1500 * Math.cos(b);
			if (spot != null) {
				bx = spot.x();
				by = spot.y();
				x = bx + 1500 * Math.sin(b);
				y = by + 1500 * Math.cos(b);
			}
			if (++n > 5000)
				return null;
		} while (sea.peak(x, y) > -120 || sea.boundary(x, y) < 300 || spot == null && (sea.peak(bx, by) > -120 || sea.boundary(bx, by) < 500) || sea.water(x, y) == 0
				|| sea.water(x, y) != sea.water(bx, by));
		var world = new GeneratedWorld(cfg, w.terrain(), w.thermalLayers(), w.currentField(), List.of(new Vec3(x, y, -60), new Vec3(bx, by, spot == null ? -60 : spot.z())));
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		var me = new OpusSubmarine();
		me.holdFire = true;
		var prey = new Prey(seed, speed, flee);
		double[] res = {1800, 1000, 1000, 1800};
		sim.run(world, List.of(me, prey), List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
			public void onTick(long tick, List<SubmarineSnapshot> s, List<TorpedoSnapshot> t) {
				var p = s.get(0).pose().position();
				prey.hx = p.x();
				prey.hy = p.y();
				res[1] = s.get(0).hp();
				if (s.get(1).hp() < res[2] && res[3] == 1800)
					res[3] = tick / 50.0;
				res[2] = s.get(1).hp();
				if (trace != null && tick % 100 == 0) {
					var q = s.get(1).pose().position();
					trace.printf(Locale.ROOT, "%6.0f me(%.0f,%.0f,%.0f h%.0f v%.1f hp%d) foe(%.0f,%.0f,%.0f h%.0f v%.1f hp%d) d %.0f est(%.0f,%.0f,%.0f sigma %.0f ping %.0f) %s order h%.0f v%.1f%n", tick / 50.0, p.x(), p.y(), p.z(),
							Math.toDegrees(s.get(0).pose().heading()), s.get(0).speed(), s.get(0).hp(), q.x(), q.y(), q.z(), Math.toDegrees(s.get(1).pose().heading()), s.get(1).speed(), s.get(1).hp(),
							Math.hypot(p.x() - q.x(), p.y() - q.y()), me.target.plane.x, me.target.plane.y, me.target.z(), me.target.sigma(), me.target.secondsSincePing(tick), s.get(0).status(), Math.toDegrees(me.heading), me.speed);
				}
				if (res[0] == 1800 && (res[2] <= 500 || res[1] <= 0)) {
					res[0] = tick / 50.0;
					sim.stop();
				}
			}

			public void onMatchEnd() {
			}
		});
		return new Out(res[0], (int) res[1], (int) res[2], res[3]);
	}

	public static void main(String[] a) throws Exception {
		for (int i = 4; i < a.length; i++) {
			String[] kv = a[i].split("=");
			var f = OpusSubmarine.class.getDeclaredField(kv[0]);
			f.setAccessible(true);
			f.setDouble(null, Double.parseDouble(kv[1]));
		}
		OpusSubmarine.RAM = 2;
		var rnd = new Random(Long.parseLong(a[1]));
		var pool = Executors.newFixedThreadPool(Integer.getInteger("threads", 20));
		var jobs = new ArrayList<Future<Out>>();
		var real = System.out;
		System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
		if (Integer.getInteger("one", -1) >= 0) {
			long seed = 0;
			for (int i = 0; i <= Integer.getInteger("one"); i++)
				seed = rnd.nextLong();
			trace = real;
			real.println(play(seed, Double.parseDouble(a[2]), a[3].equals("1")));
			System.exit(0);
		}
		for (int i = 0; i < Integer.parseInt(a[0]); i++) {
			long seed = rnd.nextLong();
			jobs.add(pool.submit(() -> play(seed, Double.parseDouble(a[2]), a[3].equals("1"))));
		}
		var out = new ArrayList<Out>();
		for (var j : jobs)
			if (j.get() != null)
				out.add(j.get());
		pool.shutdown();
		int n = out.size();
		real.printf(Locale.ROOT, "RAM %s n=%d touched %.0f%% (mean %.0f s), 500 HP taken %.0f%% (mean %.0f s), foe hull %.0f, we scraped off %.0f more, 200+ in %.0f%%%n",
				String.join(" ", Arrays.asList(a).subList(2, a.length)), n, 100.0 * out.stream().filter(o -> o.contact < 1800).count() / n,
				out.stream().mapToDouble(Out::contact).average().orElse(0), 100.0 * out.stream().filter(o -> o.foe <= 500).count() / n,
				out.stream().mapToDouble(Out::secs).average().orElse(0), out.stream().mapToDouble(Out::foe).average().orElse(0),
				out.stream().mapToDouble(o -> o.foe - o.hp).average().orElse(0), 100.0 * out.stream().filter(o -> o.hp < o.foe - 200).count() / n);
	}
}

package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;

/** Compares the predicted catch time with what a real torpedo achieves against a bolting target. */
public final class Reach {

	static final class Moving implements SubmarineController {
		final double speed, heading;
		final boolean shoots;
		final double[] log;
		boolean fired;
		double flee = Double.NaN;

		Moving(double speed, double heading, boolean shoots, double[] log) {
			this.speed = speed;
			this.heading = heading;
			this.shoots = shoots;
			this.log = log;
		}

		@Override
		public TorpedoController createTorpedoController() {
			return new OpusTorpedo();
		}

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			var self = in.self();
			var p = self.pose().position();
			double h = heading, thr = Geo.sq(speed / 15);
			if (!shoots) {
				for (var c : in.sonarContacts()) {
					if (c.classification() == SonarContact.Classification.TORPEDO)
						flee = c.bearing() + Math.PI;
				}
				if (!Double.isNaN(flee)) {
					h = Geo.wrap(flee);
					thr = 1;
				}
			}
			Helm.steer(self, h, -200, thr, true, false, out);
			if (shoots && in.tick() == 2500)
				out.activeSonarPing();
			if (shoots && !fired) {
				for (var c : in.activeSonarReturns()) {
					if (c.classification() == SonarContact.Classification.TORPEDO)
						continue;
					double flat = c.range();
					var g = in.groundVelocity();
					double x = p.x() + flat * Math.sin(c.bearing()), y = p.y() + flat * Math.cos(c.bearing());
					var m = new Mission(Mission.Kind.HUNT, in.tick(), x, y, c.estimatedDepth(), log[4], log[5], 0, 60, p.x(),
							p.y(), p.z(), g.x(), g.y(), p.z());
					out.launchTorpedo(new TorpedoLaunchCommand(c.bearing(), 0, 5, m.encode()));
					fired = true;
					log[0] = Kinematics.catchTime(p.x(), p.y(), self.pose().heading(), self.surgeSpeed(), log[2], log[3],
							log[4], log[5], 1.5, 15);
					log[1] = Math.hypot(log[2] - p.x(), log[3] - p.y());
				}
			}
		}
	}

	static String run(double range, double s1, double off, double s2, double aspect, long seed) {
		var base = GeneratedWorld.flatOcean(-600, -200);
		var cfg = new MatchConfig(seed, 50, 50 * 330, 2, 8, 1000, 50, 5, 30, -400, -700, base.config().battleArea(),
				1500, 10, -30, -1000, 15, base.config().startTime());
		// Target sits due north of the shooter when the shot goes off.
		double warm = 50;
		double hs = off, ht = Math.PI + aspect;
		double d1 = s1 * warm * 0.72, d2 = s2 * warm * 0.72;
		var spawns = List.of(new Vec3(-d1 * Math.sin(hs), -range / 2 - d1 * Math.cos(hs), -200),
				new Vec3(-d2 * Math.sin(ht), range / 2 - d2 * Math.cos(ht), -200));
		var world = new GeneratedWorld(cfg, base.terrain(), List.of(), new CurrentField(List.of()), spawns);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		double[] log = new double[8];
		double[] res = {1e9, 0, 0};
		sim.run(world, List.of(new Moving(s1, Geo.wrap(hs), true, log), new Moving(s2, Geo.wrap(ht), false, log)),
				List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), List.of(Geo.wrap(hs), Geo.wrap(ht)),
				new SimulationListener() {
					double lx, ly;

					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
						var t1 = subs.get(1).pose().position();
						log[2] = t1.x();
						log[3] = t1.y();
						log[4] = (t1.x() - lx) * 50;
						log[5] = (t1.y() - ly) * 50;
						lx = t1.x();
						ly = t1.y();
						for (var t : torps) {
							if (TRACE != null && tick % 250 == 0) {
								var q = t.pose().position();
								TRACE.printf("%5.0f torp (%.0f,%.0f,%.0f) h%.0f v%.1f fuel%.0f | tgt (%.0f,%.0f) h%.0f v%.1f%n", tick / 50.0 - 50,
										q.x(), q.y(), q.z(), Math.toDegrees(t.pose().heading()), t.speed(), t.fuelRemaining(), t1.x(), t1.y(),
										Math.toDegrees(subs.get(1).pose().heading()), subs.get(1).speed());
							}
							double d = HullGeometry.bowDistanceToHull(t, subs.get(1));
							if (d < res[0]) {
								res[0] = d;
								res[1] = tick / 50.0 - 50;
							}
						}
						res[2] = 1000 - subs.get(1).hp();
						if (tick > 3000 && torps.isEmpty())
							sim.stop();
					}

					@Override
					public void onMatchEnd() {
					}
				});
		return String.format(Locale.ROOT, "r=%4.0f s1=%4.1f off=%4.0f s2=%4.1f asp=%4.0f | predicted %6.0f actual %5.0f %s (closest %.0f dmg %.0f)",
				log[1], s1, Math.toDegrees(off), s2, Math.toDegrees(aspect), log[0] > 999 ? 999 : log[0], res[1], res[0] < 30 ? "HIT" : "miss", res[0], res[2]);
	}

	static PrintStream TRACE;

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		if (a.length > 1) {
			TRACE = real;
			real.println(run(Double.parseDouble(a[0]), Double.parseDouble(a[1]), Math.toRadians(Double.parseDouble(a[2])),
					Double.parseDouble(a[3]), Math.toRadians(Double.parseDouble(a[4])), 9));
			return;
		}
		int n = Integer.parseInt(a[0]);
		var pool = Executors.newFixedThreadPool(8);
		var rng = new Random(5);
		var fs = new ArrayList<Future<String>>();
		for (int i = 0; i < n; i++) {
			double off = (rng.nextDouble() * 2 - 1) * Math.PI, asp = (rng.nextDouble() * 2 - 1) * Math.PI;
			double s1 = 6 + rng.nextDouble() * 8, s2 = rng.nextDouble() * 12;
			double lo = 1200, hi = 3400;
			for (int k = 0; k < 12; k++) {
				double r = (lo + hi) / 2, h = Math.PI + asp;
				if (Kinematics.catchTime(0, 0, off, s1, 0, r, s2 * Math.sin(h), s2 * Math.cos(h), 1.5, 15) < 230)
					lo = r;
				else
					hi = r;
			}
			double r = lo - rng.nextDouble() * 700;
			long seed = 100 + i;
			fs.add(pool.submit(() -> run(r, s1, off, s2, asp, seed)));
		}
		for (var f : fs)
			real.println(f.get());
		pool.shutdown();
	}
}

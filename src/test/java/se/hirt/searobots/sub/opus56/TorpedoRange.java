package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;

/** Shooting gallery: one or two torpedoes against scripted evaders at set ranges. */
public final class TorpedoRange {

	record Shot(double damage, double closest, double time, boolean ownHit) {
	}

	static final class Shooter implements SubmarineController {
		final int salvo;
		int fired;
		double heading = Double.NaN;

		Shooter(int salvo) {
			this.salvo = salvo;
		}

		@Override
		public TorpedoController createTorpedoController() {
			return new OpusTorpedo();
		}

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			var self = in.self();
			var p = self.pose().position();
			if (Double.isNaN(heading))
				heading = self.pose().heading();
			Helm.steer(self, heading, p.z(), 0.1, true, true, out);
			if (in.tick() % 250 == 2)
				out.activeSonarPing();
			for (var c : in.activeSonarReturns()) {
				if (fired >= salvo)
					break;
				if (c.classification() == SonarContact.Classification.TORPEDO)
					continue;
				double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(c.estimatedDepth() - p.z())));
				var g = in.groundVelocity();
				var m = new Mission(Mission.Kind.HUNT, in.tick(), p.x() + flat * Math.sin(c.bearing()),
						p.y() + flat * Math.cos(c.bearing()), c.estimatedDepth(), 0, 0, 0, c.range() * 0.03, p.x(), p.y(),
						p.z(), g.x(), g.y(), p.z());
				out.launchTorpedo(new TorpedoLaunchCommand(c.bearing(), 0, 5, m.encode()));
				fired++;
			}
		}
	}

	static Shot run(EvaderBot.Mode mode, double range, double aspect, double offBow, long seed, int salvo, double tz) {
		var base = GeneratedWorld.flatOcean(-600, -150);
		var cfg = new MatchConfig(seed, 50, 50 * 330, 2, 8, 1000, 50, 5, 30, -400, -700, base.config().battleArea(),
				1500, 10, -30, -1000, 15, base.config().startTime());
		var spawns = List.of(new Vec3(0, 0, -150), new Vec3(0, range, tz));
		var world = new GeneratedWorld(cfg, base.terrain(), List.of(), new CurrentField(List.of()), spawns);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		double[] best = {1e9, 0, 0, 0};
		sim.run(world, List.of(new Shooter(salvo), new EvaderBot(mode)),
				List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), List.of(offBow, aspect),
				new SimulationListener() {
					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
						for (var t : torps) {
							if (TRACE != null && tick % 50 == 0) {
								var q = t.pose().position();
								var e = subs.get(1).pose().position();
								TRACE.printf("%5.0f d%.0f horiz%.0f dz%.0f torp h%.0f p%.0f v%.1f | tgt h%.0f p%.0f v%.1f z%.0f w%.3f%n", tick / 50.0,
										q.distanceTo(e), Math.hypot(q.x() - e.x(), q.y() - e.y()), q.z() - e.z(),
										Math.toDegrees(t.pose().heading()), Math.toDegrees(t.pose().pitch()), t.speed(),
										Math.toDegrees(subs.get(1).pose().heading()), Math.toDegrees(subs.get(1).pose().pitch()),
										subs.get(1).speed(), e.z(), 0.0);
							}
							double d = HullGeometry.bowDistanceToHull(t, subs.get(1));
							if (d < best[0]) {
								best[0] = d;
								best[1] = tick / 50.0;
							}
						}
						best[2] = 1000 - subs.get(1).hp();
						best[3] = 1000 - subs.get(0).hp();
						if (tick > 1200 && torps.isEmpty())
							sim.stop();
					}

					@Override
					public void onMatchEnd() {
					}
				});
		return new Shot(best[2], best[0], best[1], best[3] > 0);
	}

	static PrintStream TRACE;

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		if (a.length > 2) {
			TRACE = real;
			var rng = new Random(7);
			for (int i = 0; i < Integer.parseInt(a[2]); i++) {
				double aspect = rng.nextDouble() * 6.283, off = (rng.nextDouble() - 0.5) * 1.2, tz = -60 - rng.nextDouble() * 280;
				if (i == Integer.parseInt(a[2]) - 1)
					real.println(run(EvaderBot.Mode.valueOf(a[0]), Double.parseDouble(a[1]), aspect, off, 1000 + i, 1, tz));
			}
			return;
		}
		int n = a.length > 0 ? Integer.parseInt(a[0]) : 24;
		int salvo = a.length > 1 ? Integer.parseInt(a[1]) : 1;
		var pool = Executors.newFixedThreadPool(20);
		real.printf("%-9s", "mode");
		double[] ranges = {500, 900, 1300, 1700, 2200};
		for (double r : ranges)
			real.printf(" | %6.0fm dmg>=900 dmg>=300 medClose", r);
		real.println();
		for (var mode : EvaderBot.Mode.values()) {
			real.printf("%-9s", mode);
			for (double r : ranges) {
				var fs = new ArrayList<Future<Shot>>();
				var rng = new Random(7);
				for (int i = 0; i < n; i++) {
					double aspect = rng.nextDouble() * 6.283, off = (rng.nextDouble() - 0.5) * 1.2,
							tz = -60 - rng.nextDouble() * 280;
					long seed = 1000 + i;
					fs.add(pool.submit(() -> run(mode, r, aspect, off, seed, salvo, tz)));
				}
				int kill = 0, some = 0, own = 0;
				var close = new ArrayList<Double>();
				for (var f : fs) {
					var s = f.get();
					if (s.damage >= 900)
						kill++;
					if (s.damage >= 300)
						some++;
					if (s.ownHit)
						own++;
					close.add(s.closest);
				}
				Collections.sort(close);
				real.printf(" | %5d%% %5d%% %6.1f %s", 100 * kill / n, 100 * some / n, close.get(n / 2),
						own > 0 ? "OWN" + own : "");
			}
			real.println();
		}
		pool.shutdown();
	}
}

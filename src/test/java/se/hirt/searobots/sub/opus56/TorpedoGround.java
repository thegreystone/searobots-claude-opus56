package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;

/** Fires torpedoes across real terrain at a slow target and counts how many hit the ground. */
public final class TorpedoGround {
	static PrintStream trace;

	static final class Shooter implements SubmarineController {
		int fired;
		double heading = Double.NaN;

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
			Helm.steer(self, heading, p.z(), 0.05, true, true, out);
			if (in.tick() == 100) {
				var t = target;
				double b = Geo.bearing(p.x(), p.y(), t.x(), t.y());
				out.launchTorpedo(new TorpedoLaunchCommand(b, 0, 5,
						new Mission(Mission.Kind.HUNT, in.tick(), t.x(), t.y(), t.z(), 0, 0, 0, 60, p.x(), p.y(), p.z(), 0, 0, p.z()).encode()));
			}
		}

		Vec3 target;
	}

	static final class Sitter implements SubmarineController {
		double heading = Double.NaN;

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			var self = in.self();
			if (Double.isNaN(heading))
				heading = self.pose().heading();
			Helm.steer(self, heading, self.pose().position().z(), 0.05, true, true, out);
		}
	}

	static String run(int i) {
		var rng = new Random(900 + i);
		var cfg = MatchConfig.withDefaults(5000 + i % 12).withMatchDurationTicks(50 * 260);
		var world = Worlds.get(cfg);
		var sea = new Seabed(world.terrain(), cfg.battleArea());
		Vec3 a, b;
		for (int guard = 0;; guard++) {
			double x = (rng.nextDouble() - 0.5) * 9000, y = (rng.nextDouble() - 0.5) * 9000;
			double h = rng.nextDouble() * 6.28, r = 900 + rng.nextDouble() * 1500;
			double x2 = x + r * Math.sin(h), y2 = y + r * Math.cos(h);
			if (Math.hypot(x, y) > 6000 || Math.hypot(x2, y2) > 6000 || sea.peak(x, y) > -110 || sea.peak(x2, y2) > -110)
				continue;
			a = new Vec3(x, y, Math.max(-300, sea.peak(x, y) + 30 + rng.nextDouble() * 80));
			b = new Vec3(x2, y2, Math.max(-300, sea.peak(x2, y2) + 30 + rng.nextDouble() * 80));
			if (a.z() > -30 || b.z() > -30)
				continue;
			break;
		}
		var w2 = new GeneratedWorld(cfg, world.terrain(), world.thermalLayers(), world.currentField(), List.of(a, b));
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		var shooter = new Shooter();
		shooter.target = b;
		String[] res = {"?"};
		double off = (rng.nextDouble() - 0.5) * 4;
		double h0 = Geo.wrap(Geo.bearing(a.x(), a.y(), b.x(), b.y()) + off);
		sim.run(w2, List.of(shooter, new Sitter()), List.of(VehicleConfig.submarine(), VehicleConfig.submarine()),
				List.of(h0, rng.nextDouble() * 6.28), new SimulationListener() {
					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
						for (var t : torps) {
							var p = t.pose().position();
							if (trace != null && tick % 50 == 0) {
								trace.printf("%5.0f (%.0f,%.0f,%.0f) h%.0f p%.0f v%.1f floor%.0f d%.0f ahead", tick / 50.0, p.x(), p.y(), p.z(),
										Math.toDegrees(t.pose().heading()), Math.toDegrees(t.pose().pitch()), t.speed(),
										world.terrain().elevationAt(p.x(), p.y()), HullGeometry.bowDistanceToHull(t, subs.get(1)));
								for (int s = 30; s <= 240; s += 30)
									trace.printf(" %.0f", world.terrain().elevationAt(p.x() + s * Math.sin(t.pose().heading()), p.y() + s * Math.cos(t.pose().heading())));
								trace.println();
							}
							if (!t.alive()) {
								double d = HullGeometry.bowDistanceToHull(t, subs.get(1));
								double gap = p.z() - world.terrain().elevationAt(p.x(), p.y());
								res[0] = d < 30 ? "HIT" : String.format(Locale.ROOT, "LOST t=%.0f d=%.0f gap=%.0f off=%.0f start z%.0f floor%.0f", tick / 50.0 - 2, d, gap,
										Math.toDegrees(off), subs.get(0).pose().position().z(), world.terrain().elevationAt(subs.get(0).pose().position().x(), subs.get(0).pose().position().y()));
								sim.stop();
							}
						}
					}

					@Override
					public void onMatchEnd() {
					}
				});
		return i + " " + res[0];
	}

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		if (a.length > 1) {
			trace = real;
			real.println(run(Integer.parseInt(a[1])));
			return;
		}
		int n = Integer.parseInt(a[0]), hit = 0;
		var pool = Executors.newFixedThreadPool(8);
		var fs = new ArrayList<Future<String>>();
		for (int i = 0; i < n; i++) {
			int k = i;
			fs.add(pool.submit(() -> run(k)));
		}
		for (var f : fs) {
			String s = f.get();
			if (s.endsWith("HIT"))
				hit++;
			else
				real.println(s);
		}
		real.printf("hits %d/%d%n", hit, n);
		pool.shutdown();
	}
}

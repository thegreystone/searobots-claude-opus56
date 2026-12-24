package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.*;
import java.util.*;

/** Step responses of the helm in deep water. */
public final class HelmCheck {
	public static void main(String[] a) {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		double speed = Double.parseDouble(a[0]);
		var w = GeneratedWorld.flatOcean(-900, -150);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		SubmarineController c = (in, out) -> {
			double t = in.tick() / 50.0;
			double v = in.self().surgeSpeed();
			double thr = Geo.clamp(Geo.sq(speed / 15) + 0.5 * (speed - v), 0, 1);
			Helm.steer(in.self(), t < 60 ? 1.57 : t < 140 ? 1.57 + 1.57 : 0.2, t < 60 ? -150 : t < 140 ? -300 : -60, thr, true, false, out);
		};
		sim.run(w, List.of(c), List.of(VehicleConfig.submarine()), List.of(1.57), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> t) {
				var s = subs.getFirst();
				if (tick >= 2900 && tick % 250 == 0)
					real.printf("%4.0f h%5.0f z%6.0f p%5.1f v%4.1f rud%5.2f pl%5.2f SL%4.0f%n", tick / 50.0, Math.toDegrees(s.pose().heading()),
							s.pose().position().z(), Math.toDegrees(s.pose().pitch()), s.speed(), s.rudder(), s.sternPlanes(), s.sourceLevelDb());
				if (tick > 12500)
					sim.stop();
			}

			@Override
			public void onMatchEnd() {
			}
		});
	}
}

package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.*;
import java.util.*;

/** Speed, endurance and noise of a torpedo at a constant throttle: throttle... */
final class Burn {
	static final class Shooter implements SubmarineController {
		final double throttle;

		Shooter(double throttle) {
			this.throttle = throttle;
		}

		@Override
		public String name() {
			return "burn";
		}

		@Override
		public TorpedoController createTorpedoController() {
			return new TorpedoController() {
				@Override
				public void onLaunch(TorpedoLaunchContext c) {
				}

				@Override
				public void onTick(TorpedoInput in, TorpedoOutput out) {
					out.setThrottle(throttle);
					out.setSternPlanes(Geo.clamp(-0.5 * in.self().pitch(), -0.3, 0.3));
				}
			};
		}

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			if (in.tick() == 100)
				out.launchTorpedo(new TorpedoLaunchCommand(in.self().pose().heading(), 0, 5, ""));
		}
	}

	public static void main(String[] a) {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		for (String s : a) {
			var w = GeneratedWorld.deepFlat();
			var sim = new SimulationLoop();
			sim.setSpeedMultiplier(1e9);
			double[] way = {0, 0};
			sim.run(w, List.of(new Shooter(Double.parseDouble(s))), List.of(VehicleConfig.submarine()), new SimulationListener() {
				@Override
				public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> live) {
					for (var t : live) {
						way[0] += t.speed() / 50;
						if (tick % 3000 == 100)
							real.printf(Locale.ROOT, "throttle %s t=%d v=%.1f fuel=%.1f way=%.0f z=%.0f %s%n", s, tick / 50, t.speed(), t.fuelRemaining(), way[0], t.pose().position().z(),
									t.toString().replaceAll(".*(sourceLevel[^,]*).*", "$1"));
						if (t.fuelRemaining() <= 0 && way[1] == 0) {
							way[1] = way[0];
							real.printf(Locale.ROOT, "throttle %s DRY t=%d way=%.0f%n", s, tick / 50, way[0]);
							sim.stop();
						}
					}
					if (tick > 50 * 1500 || tick > 200 && live.isEmpty())
						sim.stop();
				}

				@Override
				public void onMatchEnd() {
				}
			});
		}
	}
}

package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.util.List;

/** Where does the CPU budget go? Runs the submarine against the harmless sparring sub, alone on one thread. */
public final class CpuCheck {

	public static void main(String[] a) throws Exception {
		int games = Integer.parseInt(a[0]), minutes = Integer.parseInt(a[1]);
		for (int g = 0; g < games; g++) {
			var cfg = MatchConfig.withDefaults(9000 + g).withMatchDurationTicks(minutes * 60 * 50);
			var sim = new SimulationLoop();
			sim.setSpeedMultiplier(1e9);
			sim.setControllerLimits(SimulationLoop.ControllerLimits.leagueDefaults());
			long[] last = {0};
			sim.run(new WorldGenerator().generate(cfg), List.of(new OpusSubmarine()), List.of(VehicleConfig.submarine()),
					new SimulationListener() {
						@Override
						public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torpedoes) {
							last[0] = tick;
						}

						@Override
						public void onMatchEnd() {
						}
					});
			System.out.printf("solo %d: %d s simulated, %d ms cpu, %s%n", g, last[0] / 50, sim.controllerCpuNanos(0) / 1_000_000,
					sim.forfeitReason(0));
		}
	}
}

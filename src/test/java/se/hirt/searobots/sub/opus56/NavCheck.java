package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;

/** Solo cruise over many maps with the competition's navigation objectives; reports groundings. */
public final class NavCheck {
	record Out(long seed, int hp, int objectives, double secs, String first, boolean forfeited, long cpu) {
	}

	static Out run(long seed, int minutes, boolean verbose, PrintStream real) {
		var cfg = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 3000);
		var world = Worlds.get(cfg);
		var o = SubmarineCompetition.generateObjectives(seed, world);
		var sub = new OpusSubmarine();
		sub.setObjectives(List.of(
				new StrategicWaypoint(o.x1(), o.y1(), -200, Purpose.PATROL, NoisePolicy.NORMAL, MovementPattern.DIRECT, 300, -1),
				new StrategicWaypoint(o.x2(), o.y2(), -200, Purpose.PATROL, NoisePolicy.NORMAL, MovementPattern.DIRECT, 300, -1)));
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		int[] hp = {1000, 0};
		String[] first = {""};
		double[] when = {0};
		boolean[] forf = {false};
		int[] stuck = {0};
		sim.run(world, List.of(sub), List.of(VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> t) {
				var s = subs.getFirst();
				var p = s.pose().position();
				if (hp[1] == 0 && Math.hypot(p.x() - o.x1(), p.y() - o.y1()) < 300)
					hp[1] = 1;
				if (hp[1] == 1 && Math.hypot(p.x() - o.x2(), p.y() - o.y2()) < 300) {
					hp[1] = 2;
					when[0] = tick / 50.0;
				}
				if (s.hp() < hp[0] && first[0].isEmpty())
					first[0] = String.format("t=%.0f (%.0f,%.0f,%.0f) h%.0f v%.1f floor=%.0f %s", tick / 50.0, p.x(), p.y(), p.z(),
							Math.toDegrees(s.pose().heading()), s.speed(), world.terrain().elevationAt(p.x(), p.y()), s.status());
				if (verbose && tick % 250 == 0)
					real.printf("%6.0f (%.0f,%.0f,%.0f) h%.0f p%.0f v%.1f floor=%.0f hp=%d thr=%.2f rud=%.2f pl=%.2f %s%n", tick / 50.0, p.x(), p.y(),
							p.z(), Math.toDegrees(s.pose().heading()), Math.toDegrees(s.pose().pitch()), s.speed(),
							world.terrain().elevationAt(p.x(), p.y()), s.hp(), s.throttle(), s.rudder(), s.sternPlanes(), s.status());
				if (tick > 3000 && Math.abs(s.speed()) < 0.5 && ++stuck[0] > 1500) {
					first[0] += " STUCK " + tick / 50 + String.format("(%.0f,%.0f,%.0f) floor=%.0f", p.x(), p.y(), p.z(), world.terrain().elevationAt(p.x(), p.y()));
					sim.stop();
				}
				hp[0] = s.hp();
				forf[0] = s.forfeited();
				if (s.hp() <= 0 || s.forfeited())
					sim.stop();
			}

			@Override
			public void onMatchEnd() {
			}
		});
		return new Out(seed, hp[0], hp[1], when[0], first[0], forf[0], sim.controllerCpuNanos(0) / 1_000_000);
	}

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		if (a.length > 2) {
			real.println(run(Long.parseLong(a[2]), Integer.parseInt(a[1]), true, real));
			return;
		}
		int n = Integer.parseInt(a[0]), min = Integer.parseInt(a[1]);
		var pool = Executors.newFixedThreadPool(16);
		var fs = new ArrayList<Future<Out>>();
		for (int i = 0; i < n; i++) {
			long seed = 5000 + i;
			fs.add(pool.submit(() -> run(seed, min, false, real)));
		}
		int hurt = 0, dead = 0, obj = 0;
		double t = 0;
		long cpu = 0;
		for (var f : fs) {
			var o = f.get();
			if (o.hp < 1000 || !o.first.isEmpty()) {
				hurt++;
				real.println("  " + o);
			}
			if (o.hp <= 0 || o.forfeited)
				dead++;
			obj += o.objectives;
			t += o.secs;
			cpu = Math.max(cpu, o.cpu);
		}
		real.printf("n=%d hurt=%d dead=%d objectives=%.2f/2 meanTime=%.0f cpuMax=%d%n", n, hurt, dead, (double) obj / n, t / n, cpu);
		pool.shutdown();
	}
}

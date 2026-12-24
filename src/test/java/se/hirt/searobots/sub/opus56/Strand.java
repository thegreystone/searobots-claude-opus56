package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.File;
import java.io.OutputStream;
import java.io.PrintStream;
import java.util.*;
import java.util.concurrent.*;

/** Drops the submarine at rest into shallow hollows of real worlds and checks that it finds its way out. */
public final class Strand {
	record Out(String where, int hp, double out, long cpu, boolean forfeited) {
	}

	private static Vec3 hollow(GeneratedWorld w, Seabed sea, Random rng) {
		for (int i = 0; i < 3000; i++) {
			double r = 6400 * Math.sqrt(rng.nextDouble()), a = rng.nextDouble() * 2 * Math.PI;
			double x = r * Math.sin(a), y = r * Math.cos(a), top = -1000;
			if (sea.peak(x, y) < -32 || w.terrain().elevationAt(x, y) > -20)
				continue;
			for (double dx = -45; dx <= 45; dx += 9)
				for (double dy = -45; dy <= 45; dy += 9)
					top = Math.max(top, w.terrain().elevationAt(x + dx, y + dy));
			if (top < -14)
				return new Vec3(x, y, -5);
		}
		return null;
	}

	static Out run(int n, int minutes, PrintStream trace) {
		var rng = new Random(new Random(n * 7919L).nextLong());
		String[] files = new File(System.getProperty("worlds", "target/worlds"))
				.list((d, f) -> f.endsWith(".bin") && f.length() < 12); // the bench's own worlds, a fixed set
		Arrays.sort(files);
		while (true) {
			String f = files[rng.nextInt(files.length)];
			var cfg = MatchConfig.withDefaults(Long.parseUnsignedLong(f.substring(0, f.length() - 4), 16))
					.withMatchDurationTicks(minutes * 3000);
			var w = Worlds.get(cfg);
			var sea = new Seabed(w.terrain(), w.config().battleArea());
			Vec3 at = hollow(w, sea, rng);
			// -Dspot=seed,x,y: one particular place in one particular world
			if (System.getProperty("spot") != null) {
				String[] q = System.getProperty("spot").split(",");
				cfg = MatchConfig.withDefaults(Long.parseLong(q[0])).withMatchDurationTicks(minutes * 3000);
				w = Worlds.get(cfg);
				at = new Vec3(Double.parseDouble(q[1]) + n * 7 % 30, Double.parseDouble(q[2]) + n * 11 % 30, 0);
				sea = new Seabed(w.terrain(), w.config().battleArea());
			}
			if (at == null)
				continue;
			var world = new GeneratedWorld(cfg, w.terrain(), w.thermalLayers(), w.currentField(), List.of(at));
			var sim = new SimulationLoop();
			sim.setSpeedMultiplier(1e9);
			int[] hp = {1000};
			double[] out = {-1};
			boolean[] forf = {false};
			var from = at;
			var ground = w.terrain();
			var chart = sea;
			sim.run(world, List.of(new OpusSubmarine()), List.of(VehicleConfig.submarine()), new SimulationListener() {
				@Override
				public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> t) {
					var s = subs.getFirst();
					var p = s.pose().position();
					hp[0] = s.hp();
					forf[0] = s.forfeited();
					if (trace != null && tick % 250 == 0)
						trace.printf("%6.0f (%.0f,%.0f,%.0f) h%.0f v%.1f floor=%.0f peak=%.0f hp=%d %s%n", tick / 50.0, p.x(), p.y(), p.z(),
								Math.toDegrees(s.pose().heading()), s.speed(), ground.elevationAt(p.x(), p.y()),
								chart.peak(p.x(), p.y()), s.hp(), s.status());
					if (chart.peak(p.x(), p.y()) < -64 && Math.hypot(p.x() - from.x(), p.y() - from.y()) > 300) {
						out[0] = tick / 50.0;
						sim.stop();
					}
					if (s.hp() <= 0 || s.forfeited())
						sim.stop();
				}

				@Override
				public void onMatchEnd() {
				}
			});
			return new Out(String.format("%d %s (%.0f,%.0f)", n, f, at.x(), at.y()), hp[0], out[0],
					sim.controllerCpuNanos(0) / 1_000_000, forf[0]);
		}
	}

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		int n = Integer.parseInt(a[0]), min = Integer.parseInt(a[1]);
		if (a.length > 2) {
			real.println(run(Integer.parseInt(a[2]), min, real));
			return;
		}
		var pool = Executors.newFixedThreadPool(8);
		var fs = new ArrayList<Future<Out>>();
		for (int i = 0; i < n; i++) {
			int k = i;
			fs.add(pool.submit(() -> run(k, min, null)));
		}
		int free = 0, lost = 0;
		double t = 0, hp = 0;
		long cpu = 0;
		for (var f : fs) {
			var o = f.get();
			if (o.out < 0)
				real.println("  " + o);
			else {
				free++;
				t += o.out;
			}
			if (o.hp <= 0 || o.forfeited)
				lost++;
			hp += o.hp;
			cpu = Math.max(cpu, o.cpu);
		}
		real.printf("n=%d free=%d lost=%d meanTime=%.0f meanHp=%.0f cpuMax=%d%n", n, free, lost, t / Math.max(1, free), hp / n, cpu);
		pool.shutdown();
	}
}

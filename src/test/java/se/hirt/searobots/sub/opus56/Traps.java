package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** How we get out of tight corners: places, seed, [FIELD=value]... Starts in narrow spots and measures the time to get 800 m away. */
final class Traps {
	record Spot(long seed, double x, double y, double z) {
	}

	record Out(Spot spot, double secs, int hp, boolean forfeit, String status) {
	}

	/** A place deep enough to float in with few ways out. */
	static Spot find(long seed, Random rnd) {
		var w = Worlds.get(MatchConfig.withDefaults(seed));
		var sea = new Seabed(w.terrain(), w.config().battleArea());
		boolean rim = rnd.nextBoolean();
		for (int n = 0; n < 20000; n++) {
			double a = rnd.nextDouble() * Geo.TWO_PI, r = rim ? 6600 + 230 * rnd.nextDouble() : 6700 * Math.sqrt(rnd.nextDouble());
			double x = r * Math.sin(a), y = r * Math.cos(a), top = sea.peak(x, y);
			if (top > -75 || sea.water(x, y) == 0)
				continue;
			int open = 0, room = 0;
			for (int k = 0; k < 36; k++) {
				double h = k * Geo.TWO_PI / 36, s = 0;
				while (s < 600 && sea.peak(x + s * Math.sin(h), y + s * Math.cos(h)) < -62
						&& (s == 0 || sea.boundary(x + s * Math.sin(h), y + s * Math.cos(h)) > 140))
					s += 20;
				open += s >= 600 ? 1 : 0;
				room += s >= 80 ? 1 : 0;
			}
			if (open >= 1 && open <= 5 && room >= 20)
				return new Spot(seed, x, y, Math.max(top + 25, -60));
		}
		return null;
	}

	static Out run(Spot s, PrintStream trace) {
		var cfg = MatchConfig.withDefaults(s.seed).withMatchDurationTicks(15 * 3000);
		var w = Worlds.get(cfg);
		var world = new GeneratedWorld(cfg, w.terrain(), w.thermalLayers(), w.currentField(), List.of(new Vec3(s.x, s.y, s.z), w.spawnPoints().get(1)));
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		double[] when = {900};
		int[] hp = {1000};
		boolean[] forf = {false};
		String[] status = {""};
		sim.run(world, List.of(new OpusSubmarine()), List.of(VehicleConfig.submarine()), new SimulationListener() {
			@Override
			public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> t) {
				var b = subs.getFirst();
				var p = b.pose().position();
				hp[0] = b.hp();
				forf[0] = b.forfeited();
				status[0] = b.status();
				if (trace != null && tick % 250 == 0)
					trace.printf(Locale.ROOT, "%5.0f (%.0f,%.0f,%.0f) h%.0f v%.1f top%.0f edge%.0f hp%d %s%n", tick / 50.0, p.x(), p.y(), p.z(), Math.toDegrees(b.pose().heading()),
							b.speed(), w.terrain().elevationAt(p.x(), p.y()), 7000 - Math.hypot(p.x(), p.y()), b.hp(), b.status());
				if (Math.hypot(p.x() - s.x, p.y() - s.y) > 800) {
					when[0] = tick / 50.0;
					sim.stop();
				}
				if (b.hp() <= 0 || b.forfeited())
					sim.stop();
			}

			@Override
			public void onMatchEnd() {
			}
		});
		return new Out(s, when[0], hp[0], forf[0], status[0]);
	}

	public static void main(String[] a) throws Exception {
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		for (int i = a[0].equals("at") ? 4 : 2; i < a.length; i++) {
			var f = OpusSubmarine.class.getDeclaredField(a[i].substring(0, a[i].indexOf('=')));
			f.setAccessible(true);
			f.setDouble(null, Double.parseDouble(a[i].substring(a[i].indexOf('=') + 1)));
		}
		if (a[0].equals("at")) {
			run(new Spot(Long.parseUnsignedLong(a[1], 16), Double.parseDouble(a[2]), Double.parseDouble(a[3]), -45), real);
			return;
		}
		int n = Integer.parseInt(a[0]);
		var rnd = new Random(Long.decode(a[1]));
		var pool = Executors.newFixedThreadPool(Integer.getInteger("threads", 20));
		var jobs = new ArrayList<Future<Out>>();
		for (int i = 0; i < n; i++) {
			long seed = rnd.nextLong(), pick = rnd.nextLong();
			jobs.add(pool.submit(() -> {
				var s = find(seed, new Random(pick));
				return s == null ? null : run(s, null);
			}));
		}
		var out = new ArrayList<Out>();
		for (var j : jobs)
			if (j.get() != null)
				out.add(j.get());
		pool.shutdown();
		out.sort(Comparator.comparingDouble(Out::secs));
		int m = out.size();
		real.printf(Locale.ROOT, "TRAPS n=%d mean %.0f s, median %.0f, p80 %.0f, p90 %.0f; still there after 15 min %.1f%%, damaged %.1f%%, forfeits %d%n", m,
				out.stream().mapToDouble(Out::secs).average().orElse(0), out.get(m / 2).secs, out.get(m * 8 / 10).secs, out.get(m * 9 / 10).secs,
				100.0 * out.stream().filter(o -> o.secs >= 900).count() / m, 100.0 * out.stream().filter(o -> o.hp < 1000).count() / m,
				out.stream().filter(Out::forfeit).count());
		for (int i = m - 1; i >= 0 && i >= m - 6; i--) {
			var o = out.get(i);
			real.printf(Locale.ROOT, "  %s %.0f %.0f  %.0f s hp %d %s%s%n", Long.toHexString(o.spot.seed), o.spot.x, o.spot.y, o.secs, o.hp, o.status, o.forfeit ? " FORFEIT" : "");
		}
	}
}

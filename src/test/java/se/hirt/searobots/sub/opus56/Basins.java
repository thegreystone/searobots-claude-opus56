package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.util.*;

/** How often the two submarines start in waters that are cut off from each other, and how deep the best passage is. */
public final class Basins {
	public static void main(String[] a) {
		var rng = new Random(Long.parseLong(a[1]));
		int n = Integer.parseInt(a[0]);
		var ways = new ArrayList<Double>();
		double[] peakAt = new double[n], fineAt = new double[n];
		for (int g = 0; g < n; g++) {
			long seed = rng.nextLong();
			var world = Worlds.get(MatchConfig.withDefaults(seed));
			var sea = new Seabed(world.terrain(), MatchConfig.withDefaults(seed).battleArea());
			var p = world.spawnPoints().get(0);
			var q = world.spawnPoints().get(1);
			double way = sea.explore(p.x(), p.y(), 60000).distance(q.x(), q.y());
			ways.add(way > 1e8 ? 99999 : way);
			peakAt[g] = passage(sea, p, q, false);
			fineAt[g] = passage(sea, p, q, true);
		}
		Collections.sort(ways);
		for (int i = 0; i < 20; i++)
			System.out.printf(" %.0f%%:%.0f", i * 5.0, ways.get(i * n / 20));
		System.out.println();
		for (double lim : new double[] {5000, 7000, 9000, 12000, 15000, 20000, 90000})
			System.out.printf(" way<%.0f: %.1f%%", lim, 100.0 * ways.stream().filter(w -> w < lim).count() / n);
		System.out.println();
		for (double[] v : new double[][] {peakAt, fineAt}) {
			Arrays.sort(v);
			for (double lim : new double[] {-64, -58, -50, -40, -30, -25, -20, -15, -10, -5, 0, 1000}) {
				int c = 0;
				for (double x : v)
					c += x <= lim ? 1 : 0;
				System.out.printf(" <=%.0f: %.1f%%", lim, 100.0 * c / n);
			}
			System.out.println();
		}
	}

	/** Highest ground on the deepest way from one to the other. */
	static double passage(Seabed sea, Vec3 p, Vec3 q, boolean fine) {
		double step = 40, e = sea.area.extent();
		int n = (int) (2 * e / step);
		double[] top = new double[n * n];
		Arrays.fill(top, 1e9);
		var pq = new PriorityQueue<double[]>(Comparator.comparingDouble(k -> k[0]));
		int s = (int) ((p.y() + e) / step) * n + (int) ((p.x() + e) / step), t = (int) ((q.y() + e) / step) * n + (int) ((q.x() + e) / step);
		pq.add(new double[] {-1000, s});
		top[s] = -1000;
		while (!pq.isEmpty()) {
			var k = pq.poll();
			int i = (int) k[1];
			if (k[0] > top[i])
				continue;
			if (i == t)
				return k[0];
			for (int d = 0; d < 4; d++) {
				int c = i % n + (d == 0 ? 1 : d == 1 ? -1 : 0), r = i / n + (d == 2 ? 1 : d == 3 ? -1 : 0);
				if (c < 0 || r < 0 || c >= n || r >= n)
					continue;
				double x = -e + (c + 0.5) * step, y = -e + (r + 0.5) * step;
				if (sea.boundary(x, y) < 130)
					continue;
				double h = Math.max(k[0], fine ? sea.shallowest(x, y) : sea.peak(x, y));
				if (h < top[r * n + c]) {
					top[r * n + c] = h;
					pq.add(new double[] {h, r * n + c});
				}
			}
		}
		return 999;
	}
}

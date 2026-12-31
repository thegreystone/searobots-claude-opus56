package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.util.*;

/** Prints a world by its seed (hex): letters are waters connected on the fine grid; then x y pairs to mark as 1, 2, ... */
public final class MapView {
	public static void main(String[] a) {
		long seed = Long.parseUnsignedLong(a[0], 16);
		var cfg = MatchConfig.withDefaults(seed);
		var world = Worlds.get(cfg);
		var sea = new Seabed(world.terrain(), cfg.battleArea());
		double e = cfg.battleArea().extent(), step = 160, fine = 40;
		int m = (int) (2 * e / fine);
		int[] comp = new int[m * m];
		int next = 0;
		var sizes = new ArrayList<Integer>();
		double limit = a.length > 1 ? Double.parseDouble(a[1]) : -57;
		for (int s = 0; s < m * m; s++) {
			if (comp[s] != 0 || !open(sea, s, m, e, fine, limit))
				continue;
			next++;
			var q = new ArrayDeque<Integer>();
			q.add(s);
			comp[s] = next;
			int size = 0;
			while (!q.isEmpty()) {
				int i = q.poll();
				size++;
				int c = i % m, r = i / m;
				for (int[] d : new int[][] {{1, 0}, {-1, 0}, {0, 1}, {0, -1}}) {
					int cc = c + d[0], rr = r + d[1], j = rr * m + cc;
					if (cc >= 0 && rr >= 0 && cc < m && rr < m && comp[j] == 0 && open(sea, j, m, e, fine, limit)) {
						comp[j] = next;
						q.add(j);
					}
				}
			}
			sizes.add(size);
		}
		System.out.println("extent " + e + " waters " + sizes + " spawns " + world.spawnPoints());
		for (double y = e - step / 2; y > -e; y -= step) {
			var sb = new StringBuilder();
			for (double x = -e + step / 2; x < e; x += step) {
				char ch = sea.boundary(x, y) < 0 ? ' ' : '#';
				int i = (int) ((y + e) / fine) * m + (int) ((x + e) / fine);
				if (ch == '#' && comp[i] > 0)
					ch = sizes.get(comp[i] - 1) < 20 ? '~' : comp[i] > 26 ? '?' : (char) ('a' + comp[i] - 1);
				else if (ch == '#' && world.terrain().elevationAt(x, y) < -15)
					ch = '+';
				for (int k = 0; k + 3 < a.length; k += 2) {
					if (Math.abs(Double.parseDouble(a[k + 2]) - x) <= step / 2 && Math.abs(Double.parseDouble(a[k + 3]) - y) <= step / 2)
						ch = (char) ('1' + k / 2);
				}
				sb.append(ch);
			}
			System.out.println(sb);
		}
	}

	private static boolean open(Seabed sea, int i, int m, double e, double fine, double limit) {
		double x = -e + (i % m + 0.5) * fine, y = -e + (i / m + 0.5) * fine;
		return sea.boundary(x, y) > 200 && sea.peak(x, y) < limit;
	}
}

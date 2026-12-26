package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.MatchConfig;

/** Shows how one place of a world is reached from another: seed (hex), from x y, to x y. */
public final class Doors {
	public static void main(String[] a) {
		var cfg = MatchConfig.withDefaults(Long.parseUnsignedLong(a[0], 16));
		var sea = new Seabed(Worlds.get(cfg).terrain(), cfg.battleArea());
		double x = Double.parseDouble(a[1]), y = Double.parseDouble(a[2]), gx = Double.parseDouble(a[3]), gy = Double.parseDouble(a[4]);
		var d = sea.door(x, y, gx, gy);
		System.out.printf("waters %d -> %d, chart way %.0f, crossing %.0f, door %s%n", sea.water(x, y), sea.water(gx, gy),
				sea.explore(x, y, 60000).distance(gx, gy), sea.crossing(x, y, gx, gy), d == null ? "none" : (int) d[0] + "," + (int) d[1]);
		if (d != null) {
			var w = sea.wade(d[0], d[1], sea.water(d[0], d[1]));
			System.out.println(w == null ? "no way through" : "wade of " + w.length + " points to " + (int) w[w.length - 1][0] + "," + (int) w[w.length - 1][1]);
		}
	}
}

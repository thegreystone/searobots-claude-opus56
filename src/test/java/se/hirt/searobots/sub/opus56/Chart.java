package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.MatchConfig;

import java.util.Random;

/** Prints the chart of a game's water: master seed, game number, centre x, y, cell size. */
public final class Chart {
	public static void main(String[] a) {
		var rng = new Random(Long.parseLong(a[0]));
		long seed = 0;
		for (int g = 0; g < Integer.parseInt(a[1]); g++)
			seed = rng.nextLong();
		var cfg = MatchConfig.withDefaults(seed);
		var world = Worlds.get(cfg);
		var sea = new Seabed(world.terrain(), cfg.battleArea());
		double cx = Double.parseDouble(a[2]), cy = Double.parseDouble(a[3]), step = Double.parseDouble(a[4]);
		for (int r = 22; r >= -22; r--) {
			System.out.printf("%6.0f ", cy + r * step);
			for (int c = -45; c <= 45; c++) {
				double x = cx + c * step, y = cy + r * step, top = sea.peak(x, y);
				System.out.print(sea.boundary(x, y) < 0 ? " " : r == 0 && c == 0 ? "@" : top > -15 ? "M" : top > -54 ? "#"
						: top > -120 ? "+" : top > -200 ? "-" : ".");
			}
			System.out.println();
		}
		System.out.printf("x from %.0f to %.0f; M island, # above -54, + above -120, - above -200%n", cx - 45 * step, cx + 45 * step);
	}
}

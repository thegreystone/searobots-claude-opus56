package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

/** Prints the ground around a spot: seed x y [step]. */
final class Look {
	public static void main(String[] a) {
		var cfg = MatchConfig.withDefaults(Long.parseLong(a[0]));
		var w = Worlds.get(cfg);
		double x = Double.parseDouble(a[1]), y = Double.parseDouble(a[2]), step = a.length > 3 ? Double.parseDouble(a[3]) : 20;
		System.out.println("cell " + w.terrain().getCellSize());
		for (int r = 10; r >= -10; r--) {
			var s = new StringBuilder(String.format("%6.0f ", y + r * step));
			for (int c = -10; c <= 10; c++)
				s.append(String.format("%5.0f", w.terrain().elevationAt(x + c * step, y + r * step)));
			System.out.println(s);
		}
		var way = new Seabed(w.terrain(), w.config().battleArea()).wade(x, y, 0);
		System.out.println(way == null ? "walled in" : "way out: " + way.length + " points to " + java.util.Arrays.toString(way[way.length - 1]));
	}
}

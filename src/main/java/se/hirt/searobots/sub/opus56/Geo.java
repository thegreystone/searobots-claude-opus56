package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.TerrainMap;

/**
 * Small geometry toolbox. Bearings are radians clockwise from north (+y), x is east, z is negative
 * depth.
 */
final class Geo {

	static final double TWO_PI = 2 * Math.PI;

	private Geo() {
	}

	static double wrap(double a) {
		double r = a % TWO_PI;
		return r < 0 ? r + TWO_PI : r;
	}

	/** Signed smallest rotation that takes heading {@code from} to heading {@code to}. */
	static double turn(double from, double to) {
		double d = to - from;
		if (d > 9 || d < -9)
			d %= TWO_PI;
		if (d > Math.PI)
			d -= TWO_PI;
		else if (d < -Math.PI)
			d += TWO_PI;
		return d;
	}

	static double bearing(double fromX, double fromY, double toX, double toY) {
		return wrap(Math.atan2(toX - fromX, toY - fromY));
	}

	/** Plain distance; much cheaper than Math.hypot, which guards against overflow. */
	static double dist(double dx, double dy) {
		return Math.sqrt(dx * dx + dy * dy);
	}

	static double clamp(double v, double lo, double hi) {
		return v < lo ? lo : Math.min(v, hi);
	}

	static double sq(double v) {
		return v * v;
	}

	/** Highest sea floor elevation on the straight segment between two points. */
	static double ridge(TerrainMap terrain, double x0, double y0, double x1, double y1, double step) {
		double len = Math.hypot(x1 - x0, y1 - y0);
		int n = Math.max(1, (int) Math.ceil(len / step));
		double top = Double.NEGATIVE_INFINITY;
		for (int i = 0; i <= n; i++) {
			double f = (double) i / n;
			top = Math.max(top, terrain.elevationAt(x0 + (x1 - x0) * f, y0 + (y1 - y0) * f));
		}
		return top;
	}
}

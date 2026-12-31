package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.TerrainMap;

/**
 * Where can the enemy be? A ping finds everything it can see, at any range, and nothing behind a
 * ridge. So every silent ping empties all water in view, and what is left spreads out again as fast
 * as a submarine moves. The next place to look from is the one that shows the most of what is left
 * per second of travel.
 */
final class Hunt {

	/** Depths a submarine may be at; how much of a cell is in view depends on them. */
	private static final double[] DEPTHS = {-60, -130, -220};
	private static final double CELL = 160, STEP = 60, POST = 640;
	private static final int RAYS = 300;
	/** Seconds a look costs on top of the way there; the higher, the farther we go for a good view. */
	static double PAUSE = 300;
	/** How fast what we know goes stale: share that moves on to each neighbour cell every 15 seconds. */
	static double DRIFT = 0.16;
	/** Seconds until a place is worth a second look. */
	static double TIRED = 1500;
	/** Ground above this leaves no water for a submarine. */
	private static final double DRY = -40;

	private final TerrainMap terrain;
	private final Seabed sea;
	private final int n;
	private final double origin;
	private final boolean[] water;
	private final float[] ground;
	private float[] mass, next;
	private final int steps;
	private final float[] horizon;

	/** Places to look from, and how much of every cell they see (computed when first needed). */
	private final java.util.List<double[]> posts = new java.util.ArrayList<>();
	private byte[][] views;
	/** When we last looked from each place, in seconds. */
	private double[] looked;
	private double[] goal;
	/** The water we are in, and when we last came in or noticed the enemy. */
	private int home;
	private double lastSign;

	Hunt(Seabed sea) {
		this.sea = sea;
		terrain = sea.terrain;
		double extent = sea.area.extent();
		n = (int) Math.ceil(2 * extent / CELL);
		origin = -n * CELL / 2;
		water = new boolean[n * n];
		ground = new float[n * n];
		mass = new float[n * n];
		next = new float[n * n];
		for (int i = 0; i < n * n; i++) {
			double x = x(i), y = y(i);
			ground[i] = (float) terrain.elevationAt(x, y);
			water[i] = sea.boundary(x, y) > 0 && ground[i] < DRY;
		}
		steps = (int) (2.9 * extent / STEP);
		horizon = new float[RAYS * steps];
		forget();
	}

	private double x(int i) {
		return origin + (i % n + 0.5) * CELL;
	}

	private double y(int i) {
		return origin + (i / n + 0.5) * CELL;
	}

	/** Back to knowing nothing. */
	void forget() {
		for (int i = 0; i < mass.length; i++)
			mass[i] = water[i] ? 1 : 0;
		normalise();
	}

	/** The enemy is around here, give or take. */
	void seen(double x, double y, double sigma, double now) {
		lastSign = now;
		float sum = 0;
		for (int i = 0; i < mass.length; i++) {
			double d2 = Geo.sq(x(i) - x) + Geo.sq(y(i) - y);
			mass[i] = water[i] ? (float) (Math.exp(-d2 / (2 * sigma * sigma)) + 1e-6) : 0;
			sum += mass[i];
		}
		if (sum < 1e-3)
			forget();
		else
			normalise();
	}

	private void normalise() {
		double sum = 0;
		for (float m : mass)
			sum += m;
		// Seen everything and found nothing: something was missed, start over.
		if (sum < 1e-9) {
			for (int i = 0; i < mass.length; i++)
				sum += mass[i] = water[i] ? 1 : 0;
		}
		float f = (float) (1 / Math.max(1e-9, sum));
		for (int i = 0; i < mass.length; i++)
			mass[i] *= f;
	}

	/** Lets whatever is out there move about for some 15 seconds. */
	void spread() {
		float share = (float) DRIFT / 3;
		for (int pass = 0; pass < 3; pass++) {
			for (int r = 0; r < n; r++) {
				for (int c = 0; c < n; c++) {
					int i = r * n + c;
					if (!water[i]) {
						next[i] = 0;
						continue;
					}
					float own = mass[i], flow = 0;
					if (c > 0 && water[i - 1])
						flow += mass[i - 1] - own;
					if (c < n - 1 && water[i + 1])
						flow += mass[i + 1] - own;
					if (r > 0 && water[i - n])
						flow += mass[i - n] - own;
					if (r < n - 1 && water[i + n])
						flow += mass[i + n] - own;
					next[i] = own + share * flow;
				}
			}
			var t = mass;
			mass = next;
			next = t;
		}
	}

	/** A ping sent from here found nothing. */
	void silent(double x, double y, double z, double now) {
		look(x, y, z);
		for (int k = 0; looked != null && k < looked.length; k++) {
			if (Geo.dist(posts.get(k)[0] - x, posts.get(k)[1] - y) < 450)
				looked[k] = now;
		}
		for (int i = 0; i < mass.length; i++) {
			if (mass[i] > 0)
				mass[i] *= 1 - 0.97f * view(i, x, y, z);
		}
		normalise();
	}

	/** Steepest upward line of sight to the ground so far, along every bearing. */
	private void look(double x, double y, double z) {
		double limit = sea.area.extent() + CELL;
		for (int a = 0; a < RAYS; a++) {
			double sin = Math.sin(a * Geo.TWO_PI / RAYS), cos = Math.cos(a * Geo.TWO_PI / RAYS);
			float top = -1e9f;
			int base = a * steps;
			boolean out = false;
			for (int s = 0; s < steps; s++) {
				horizon[base + s] = top;
				double d = (s + 1) * STEP, px = x + d * sin, py = y + d * cos;
				out |= Math.abs(px) > limit || Math.abs(py) > limit;
				if (!out)
					top = Math.max(top, (float) ((terrain.elevationAt(px, py) - z) / d));
			}
		}
	}

	/** Share of the depths of a cell that are in view after {@link #look}. */
	private float view(int i, double x, double y, double z) {
		double dx = x(i) - x, dy = y(i) - y, d = Geo.dist(dx, dy);
		if (d < 2 * STEP)
			return 1;
		int a = (int) Math.round(Math.atan2(dx, dy) * RAYS / Geo.TWO_PI);
		a = (a + RAYS) % RAYS;
		// The target's own surroundings do not hide it.
		int s = Math.min(steps - 1, (int) (d / STEP) - 1);
		double slope = horizon[a * steps + s];
		int seen = 0;
		for (double t : DEPTHS) {
			double depth = Math.min(-15, Math.max(t, ground[i] + 25));
			if ((depth - z) / d > slope)
				seen++;
		}
		return seen / (float) DEPTHS.length;
	}

	/**
	 * Where to go for the next look around.
	 *
	 * @param depth
	 *            the depth we search at
	 * @param confined
	 *            whether to stay out of waters that can only be reached over the shoals
	 */
	double[] goal(double x, double y, double depth, double speed, double now, boolean confined) {
		int here = sea.water(x, y);
		if (here > 0 && here != home) {
			home = here;
			lastSign = now;
		}
		if (views == null)
			survey();
		var field = sea.explore(x, y, 40000);
		double best = 0;
		int choice = -1;
		for (int k = 0; k < posts.size(); k++) {
			double[] p = posts.get(k);
			double way = field.distance(p[0], p[1]);
			boolean over = way > 1e8 && !confined;
			if (over)
				way = 600 + sea.crossing(x, y, p[0], p[1]);
			if (way > 1e8)
				continue;
			if (way < 200)
				way = 200;
			if (views[k] == null)
				views[k] = survey(p, depth);
			double gain = 0;
			for (int i = 0; i < mass.length; i++)
				gain += mass[i] * views[k][i];
			// Whatever a second look from the same place promises, the first one did not deliver.
			double score = gain * Geo.clamp((now - looked[k]) / TIRED, 0.02, 1) / (way / speed + PAUSE);
			// The longer nothing stirs in here, the more likely it is that they are over there.
			if (over)
				score *= Geo.clamp((now - lastSign - 300) / 240, 0.5, 12);
			if (goal != null && goal[0] == p[0] && goal[1] == p[1])
				score *= 1.25;
			if (score > best) {
				best = score;
				choice = k;
			}
		}
		if (choice < 0)
			return null;
		goal = posts.get(choice);
		return goal;
	}

	private void survey() {
		int m = (int) (sea.area.extent() / POST);
		for (int r = -m; r <= m; r++) {
			for (int c = -m; c <= m; c++) {
				double px = c * POST, py = r * POST;
				if (sea.boundary(px, py) > 450 && sea.peak(px, py) < Seabed.SHOAL - 20)
					posts.add(new double[] {px, py});
			}
		}
		views = new byte[posts.size()][];
		looked = new double[posts.size()];
		java.util.Arrays.fill(looked, -1e6);
	}

	private byte[] survey(double[] p, double depth) {
		double z = Math.max(depth, sea.peak(p[0], p[1]) + Seabed.CLEARANCE);
		look(p[0], p[1], z);
		byte[] v = new byte[n * n];
		for (int i = 0; i < v.length; i++) {
			// Finding someone at arm's length means a shoot-out nobody survives.
			if (water[i])
				v[i] = (byte) Math.round(12 * view(i, p[0], p[1], z)
						* Geo.clamp(Geo.dist(x(i) - p[0], y(i) - p[1]) / 2200, 0.2, 1));
		}
		return v;
	}
}

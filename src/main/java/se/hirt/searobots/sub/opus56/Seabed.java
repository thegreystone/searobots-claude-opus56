package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.BattleArea;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.Vec3;

import java.util.Arrays;

/**
 * Terrain questions the submarine asks: how shallow is it near here, is a route open, which way
 * around. Works on a coarse grid holding the highest ground in each neighbourhood, so a single
 * lookup covers the whole hull with some margin.
 */
final class Seabed {

	/** Height the hull's centre keeps above the highest ground nearby. */
	static final double CLEARANCE = 24;
	/** The shallowest depth we are willing to run at. */
	static final double CEILING = -30;
	private static final int BLOCK = 4;

	final TerrainMap terrain;
	final BattleArea area;
	private final float[] peaks;
	/** Highest ground in each block, without its neighbours. */
	private final float[] tops;
	private final int cols, rows;
	private final double cell, x0, y0;

	Seabed(TerrainMap terrain, BattleArea area) {
		this.terrain = terrain;
		this.area = area;
		cell = terrain.getCellSize() * BLOCK;
		x0 = terrain.getOriginX();
		y0 = terrain.getOriginY();
		cols = terrain.getCols() / BLOCK + 1;
		rows = terrain.getRows() / BLOCK + 1;
		float[] raw = new float[cols * rows];
		java.util.Arrays.fill(raw, -5000f);
		for (int r = 0; r < terrain.getRows(); r++) {
			for (int c = 0; c < terrain.getCols(); c++) {
				int i = r / BLOCK * cols + c / BLOCK;
				raw[i] = Math.max(raw[i], (float) terrain.elevationAtGrid(c, r));
			}
		}
		tops = raw;
		peaks = new float[cols * rows];
		for (int r = 0; r < rows; r++) {
			for (int c = 0; c < cols; c++) {
				float top = -5000f;
				for (int dr = -1; dr <= 1; dr++) {
					for (int dc = -1; dc <= 1; dc++) {
						int rr = r + dr, cc = c + dc;
						if (rr >= 0 && cc >= 0 && rr < rows && cc < cols)
							top = Math.max(top, raw[rr * cols + cc]);
					}
				}
				peaks[r * cols + c] = top;
			}
		}
		buildChart();
	}

	/** Highest ground within roughly 40-80 m. */
	double peak(double x, double y) {
		int c = (int) ((x - x0) / cell), r = (int) ((y - y0) / cell);
		if (c < 0 || r < 0 || c >= cols || r >= rows)
			return -1000;
		return peaks[r * cols + c];
	}

	/** Is the line between two places clear of the ground? Sonar sees along it, however far, but not through a ridge. */
	boolean sees(double ax, double ay, double az, double bx, double by, double bz) {
		double len = Geo.dist(bx - ax, by - ay);
		int n = (int) (len / 45);
		for (int i = 1; i < n; i++) {
			double f = (double) i / n;
			if (terrain.elevationAt(ax + (bx - ax) * f, ay + (by - ay) * f) > az + (bz - az) * f)
				return false;
		}
		return true;
	}

	/** Length of clear water straight ahead, up to a limit. */
	double clear(double x, double y, double heading, double limit) {
		double s = 0, dx = Math.sin(heading), dy = Math.cos(heading);
		while (s < limit && (s < 40 || peak(x + s * dx, y + s * dy) < SHOAL) && boundary(x + s * dx, y + s * dy) > Math.min(150, boundary(x, y) - 5))
			s += 20;
		return s;
	}

	double boundary(double x, double y) {
		return area.distanceToBoundary(x, y);
	}

	double peakAlong(double ax, double ay, double bx, double by) {
		double len = Math.hypot(bx - ax, by - ay);
		int n = Math.max(1, (int) (len / 40));
		double top = -5000;
		for (int i = 0; i <= n; i++) {
			double f = (double) i / n;
			top = Math.max(top, peak(ax + (bx - ax) * f, ay + (by - ay) * f));
		}
		return top;
	}

	// ── Route finding ────────────────────────────────────────────────

	/** Ground above this blocks a route. */
	static final double SHOAL = -64;
	private static final int CHART_CELL = 2;
	/** What a step costs close to the edge, and where we got stuck before. */
	private static final float RIM = 40, SNAG = 25;
	private int chartCols, chartRows;
	private double chartStep;
	private float[] chartCost;
	private float[] chartTop;
	private float[] reached;
	private int[] cameFrom;
	private long[] heap;
	private int heapSize;

	private void buildChart() {
		chartStep = cell * CHART_CELL;
		chartCols = cols / CHART_CELL + 1;
		chartRows = rows / CHART_CELL + 1;
		chartCost = new float[chartCols * chartRows];
		chartTop = new float[chartCols * chartRows];
		for (int r = 0; r < chartRows; r++) {
			for (int c = 0; c < chartCols; c++) {
				double x = x0 + (c + 0.5) * chartStep, y = y0 + (r + 0.5) * chartStep;
				double top = -5000;
				for (int dy = -1; dy <= 0; dy++) {
					for (int dx = -1; dx <= 0; dx++)
						top = Math.max(top, peak(x + (dx + 0.5) * cell, y + (dy + 0.5) * cell));
				}
				double border = boundary(x, y);
				float cost = 1 + 2.5f * (float) Geo.clamp((top + 170) / 100, 0, 1);
				// Out of bounds in practice, but a route has to start and end somewhere.
				if (top > SHOAL || border < 250)
					cost = top > WALL || border < 120 ? 2000 : border >= 250 ? 12 : RIM;
				chartCost[r * chartCols + c] = cost;
				chartTop[r * chartCols + c] = border < 250 ? 0 : (float) top;
			}
		}
		reached = new float[chartCols * chartRows];
		cameFrom = new int[chartCols * chartRows];
		heap = new long[4096];
	}

	/** Makes routes keep away from a place where we got stuck. */
	void avoid(double x, double y, double radius) {
		int n = (int) Math.ceil(radius / chartStep);
		for (int dr = -n; dr <= n; dr++) {
			for (int dc = -n; dc <= n; dc++) {
				double px = x + dc * chartStep, py = y + dr * chartStep;
				if (Math.hypot(px - x, py - y) <= radius && Math.abs(px) < -x0 && Math.abs(py) < -y0)
					chartCost[chartIndex(px, py)] += SNAG;
			}
		}
	}

	private int chartIndex(double x, double y) {
		int c = (int) Geo.clamp((x - x0) / chartStep, 0, chartCols - 1);
		int r = (int) Geo.clamp((y - y0) / chartStep, 0, chartRows - 1);
		return r * chartCols + c;
	}

	private double chartX(int i) {
		return x0 + (i % chartCols + 0.5) * chartStep;
	}

	private double chartY(int i) {
		return y0 + (i / chartCols + 0.5) * chartStep;
	}

	private void push(float key, int node) {
		if (heapSize == heap.length)
			heap = Arrays.copyOf(heap, heap.length * 2);
		long v = ((long) Float.floatToIntBits(key) << 32) | node;
		int i = heapSize++;
		while (i > 0) {
			int parent = (i - 1) >> 1;
			if (heap[parent] <= v)
				break;
			heap[i] = heap[parent];
			i = parent;
		}
		heap[i] = v;
	}

	private long pop() {
		long top = heap[0], v = heap[--heapSize];
		int i = 0;
		while (true) {
			int child = 2 * i + 1;
			if (child >= heapSize)
				break;
			if (child + 1 < heapSize && heap[child + 1] < heap[child])
				child++;
			if (heap[child] >= v)
				break;
			heap[i] = heap[child];
			i = child;
		}
		heap[i] = v;
		return top;
	}

	/**
	 * Next point to steer for on the way to a goal: the goal itself when the way is open, otherwise
	 * the farthest visible point of an A* route around the shoals.
	 */
	double[] leg(Vec3 me, double gx, double gy) {
		if (peakAlong(me.x(), me.y(), gx, gy) < SHOAL)
			return new double[] {gx, gy};
		// Search backwards from the goal so the route can be walked straight from our position.
		int start = chartIndex(gx, gy), end = chartIndex(me.x(), me.y());
		Arrays.fill(reached, Float.MAX_VALUE);
		heapSize = 0;
		reached[start] = 0;
		cameFrom[start] = -1;
		push(0, start);
		double ex = chartX(end), ey = chartY(end);
		while (heapSize > 0) {
			int i = (int) pop();
			if (i == end)
				break;
			int c = i % chartCols, r = i / chartCols;
			for (int dr = -1; dr <= 1; dr++) {
				for (int dc = -1; dc <= 1; dc++) {
					int cc = c + dc, rr = r + dr;
					if ((dr | dc) == 0 || cc < 0 || rr < 0 || cc >= chartCols || rr >= chartRows)
						continue;
					int j = rr * chartCols + cc;
					float d = reached[i] + (dr != 0 && dc != 0 ? 1.4142f : 1f) * 0.5f * (chartCost[i] + chartCost[j]);
					if (d < reached[j]) {
						reached[j] = d;
						cameFrom[j] = i;
						push(d + (float) (Math.hypot(chartX(j) - ex, chartY(j) - ey) / chartStep), j);
					}
				}
			}
		}
		double[] best = null;
		int i = end;
		for (int n = 0; n < 400 && i >= 0; n++) {
			i = cameFrom[i];
			if (i < 0)
				break;
			double x = chartX(i), y = chartY(i);
			double d = Math.hypot(x - me.x(), y - me.y());
			if (best == null ? d > 160 : peakAlong(me.x(), me.y(), x, y) < SHOAL)
				best = new double[] {x, y};
			else if (best != null)
				break;
		}
		return best != null ? best : new double[] {gx, gy};
	}

	// ── Other waters ─────────────────────────────────────────────────

	/** Highest ground worth creeping over at the surface. */
	private static final double SADDLE = -12;

	/** Shortest ways from one place over the fine grid, shallow saddles and narrow channels included. */
	private final class Crossings {
		private final float[] dist = new float[cols * rows];
		private final int[] from = new int[cols * rows];
		private final double x, y;

		Crossings(double x, double y) {
			this.x = x;
			this.y = y;
			Arrays.fill(dist, Float.MAX_VALUE);
			heapSize = 0;
			int start = index(x, y);
			dist[start] = 0;
			from[start] = -1;
			push(0, start);
			while (heapSize > 0) {
				long top = pop();
				int i = (int) top;
				float key = Float.intBitsToFloat((int) (top >>> 32));
				if (key > dist[i])
					continue;
				int c = i % cols, r = i / cols;
				for (int dr = -1; dr <= 1; dr++) {
					for (int dc = -1; dc <= 1; dc++) {
						int cc = c + dc, rr = r + dr, j = rr * cols + cc;
						if ((dr | dc) == 0 || cc < 0 || rr < 0 || cc >= cols || rr >= rows)
							continue;
						if (tops[j] > SADDLE || boundary(centreX(j), centreY(j)) < 200)
							continue;
						// We creep where it is shallow, and the shallower the riskier.
						float d = key + (dr != 0 && dc != 0 ? 1.4142f : 1f) * (float) cell
								* (peaks[j] > -60 ? 4 + 0.1f * Math.min(60, peaks[j] + 60) : 1f);
						if (d < dist[j]) {
							dist[j] = d;
							from[j] = i;
							push(d, j);
						}
					}
				}
			}
		}
	}

	private Crossings crossings;

	private int index(double x, double y) {
		int c = (int) Geo.clamp((x - x0) / cell, 0, cols - 1), r = (int) Geo.clamp((y - y0) / cell, 0, rows - 1);
		return r * cols + c;
	}

	private double centreX(int i) {
		return x0 + (i % cols + 0.5) * cell;
	}

	private double centreY(int i) {
		return y0 + (i / cols + 0.5) * cell;
	}

	private Crossings crossings(double x, double y) {
		if (crossings == null || Math.hypot(crossings.x - x, crossings.y - y) > 1500)
			crossings = new Crossings(x, y);
		return crossings;
	}

	/** Length of the way from about here into another water, or a huge number when there is none. */
	double crossing(double x, double y, double gx, double gy) {
		return crossings(x, y).dist[index(gx, gy)];
	}

	/** The last place in our own water on the way into another one; null when there is no way. */
	double[] door(double x, double y, double gx, double gy) {
		var ways = crossings(x, y);
		int i = index(gx, gy), home = water(x, y);
		if (ways.dist[i] == Float.MAX_VALUE)
			return null;
		while (i >= 0 && (water(centreX(i), centreY(i)) != home || peaks[i] > SHOAL))
			i = ways.from[i];
		return i < 0 ? null : new double[] {centreX(i), centreY(i)};
	}

	// ── Reachable water ──────────────────────────────────────────────

	/** Ground above this cannot be crossed even in an emergency. */
	private static final double WALL = -58;

	/** Shortest-path field from one position: how far every cell is and how to get there. */
	final class Reach {
		private final float[] dist = new float[chartCols * chartRows];
		private final int[] from = new int[chartCols * chartRows];
		private final int origin;
		private final double ox, oy;

		private Reach(double x, double y) {
			ox = x;
			oy = y;
			origin = chartIndex(x, y);
			Arrays.fill(dist, Float.MAX_VALUE);
		}

		/** Length of the way there, or a huge number when there is none. */
		double distance(double x, double y) {
			return dist[chartIndex(x, y)];
		}

		/** Well separated destinations, farthest first. */
		java.util.List<double[]> goals(double distance, double spacing, int max) {
			var out = new java.util.ArrayList<double[]>();
			for (double d = distance; d > 500 && out.size() < max; d -= 500) {
				for (int i = 0; i < dist.length && out.size() < max; i++) {
					if (dist[i] > d || dist[i] < d - 1.5 * chartStep)
						continue;
					double x = chartX(i), y = chartY(i);
					boolean near = false;
					for (double[] g : out)
						near |= Math.hypot(g[0] - x, g[1] - y) < spacing;
					if (!near)
						out.add(new double[] {x, y, i, dist[i]});
				}
			}
			return out;
		}

		/** Route to a goal as a list of turning points, corners cut where the water allows. */
		double[][] path(double[] goal) {
			var nodes = new java.util.ArrayList<double[]>();
			for (int i = (int) goal[2]; i >= 0 && i != origin && nodes.size() < 400; i = from[i])
				nodes.add(new double[] {chartX(i), chartY(i)});
			java.util.Collections.reverse(nodes);
			var out = new java.util.ArrayList<double[]>();
			double x = ox, y = oy;
			for (int i = 0; i < nodes.size();) {
				int j = i;
				for (int k = Math.min(nodes.size() - 1, i + 24); k > i; k -= 3) {
					if (peakAlong(x, y, nodes.get(k)[0], nodes.get(k)[1]) < WALL) {
						j = k;
						break;
					}
				}
				double[] n = nodes.get(j);
				out.add(n);
				x = n[0];
				y = n[1];
				i = j + 1;
			}
			return out.toArray(double[][]::new);
		}
	}

	/** Explores all water within {@code limit} metres of travel. */
	Reach explore(double x, double y, double limit) {
		var field = new Reach(x, y);
		heapSize = 0;
		field.dist[field.origin] = 0;
		field.from[field.origin] = -1;
		push(0, field.origin);
		while (heapSize > 0) {
			long top = pop();
			int i = (int) top;
			float key = Float.intBitsToFloat((int) (top >>> 32));
			if (key > field.dist[i] || key > limit)
				continue;
			int c = i % chartCols, r = i / chartCols;
			for (int dr = -1; dr <= 1; dr++) {
				for (int dc = -1; dc <= 1; dc++) {
					int cc = c + dc, rr = r + dr;
					if ((dr | dc) == 0 || cc < 0 || rr < 0 || cc >= chartCols || rr >= chartRows)
						continue;
					int j = rr * chartCols + cc;
					if (chartTop[j] > WALL)
						continue;
					float d = key + (dr != 0 && dc != 0 ? 1.4142f : 1f) * (float) chartStep;
					if (d < field.dist[j]) {
						field.dist[j] = d;
						field.from[j] = i;
						push(d, j);
					}
				}
			}
		}
		return field;
	}

	// ── Wading ───────────────────────────────────────────────────────

	private static final int WADE_SPAN = 141, CROSS_SPAN = 281;
	private static final double WADE_STEP = 20;
	/** Highest ground the hull slides over at the surface. */
	private static final double AWASH = -10;

	/** Which of the large connected waters every chart cell belongs to; zero for the rest. */
	private int[] waters;

	/** Is this deep enough for ordinary running, and part of a large stretch of such water? */
	boolean open(double x, double y) {
		return peak(x, y) < SHOAL && water(x, y) > 0;
	}

	/** Number of the large stretch of open water this belongs to, zero if none. */
	int water(double x, double y) {
		if (waters == null) {
			int n = chartTop.length, label = 0;
			waters = new int[n];
			boolean[] seen = new boolean[n];
			int[] queue = new int[n];
			for (int first = 0; first < n; first++) {
				if (seen[first] || chartTop[first] > SHOAL)
					continue;
				int head = 0, tail = 0;
				queue[tail++] = first;
				seen[first] = true;
				while (head < tail) {
					int i = queue[head++], c = i % chartCols;
					for (int j : new int[] {c > 0 ? i - 1 : -1, c < chartCols - 1 ? i + 1 : -1, i - chartCols, i + chartCols}) {
						if (j >= 0 && j < n && !seen[j] && chartTop[j] <= SHOAL) {
							seen[j] = true;
							queue[tail++] = j;
						}
					}
				}
				if (tail <= n / 100)
					continue;
				label++;
				for (int k = 0; k < tail; k++)
					waters[queue[k]] = label;
			}
		}
		return waters[chartIndex(x, y)];
	}

	/** Does the hull, lying at the surface, clear the ground? */
	boolean clears(double x, double y, double heading) {
		for (double s = -40; s <= 40; s += 20) {
			if (shallowest(x + s * Math.sin(heading), y + s * Math.cos(heading)) > AWASH)
				return false;
		}
		return true;
	}

	/** Highest ground right under the hull. */
	double shallowest(double x, double y) {
		double top = -5000;
		for (int dy = -1; dy <= 1; dy++) {
			for (int dx = -1; dx <= 1; dx++)
				top = Math.max(top, terrain.elevationAt(x + 9 * dx, y + 9 * dy));
		}
		return top;
	}

	/**
	 * Way out of a hollow among the shoals where the ordinary margins leave no course at all: over
	 * the lowest saddle to the nearest open water, looked up on the real ground instead of the
	 * neighbourhood peaks. Points are 20 m apart; null when we are walled in.
	 *
	 * @param leaving
	 *            the water we want to get out of, zero if any will do
	 */
	double[][] wade(double x, double y, int leaving) {
		int n = leaving == 0 ? WADE_SPAN : CROSS_SPAN, mid = n / 2;
		float[] dist = new float[n * n];
		int[] from = new int[n * n];
		Arrays.fill(dist, Float.MAX_VALUE);
		heapSize = 0;
		int origin = mid * n + mid;
		dist[origin] = 0;
		from[origin] = -1;
		push(0, origin);
		while (heapSize > 0) {
			long head = pop();
			int i = (int) head;
			float key = Float.intBitsToFloat((int) (head >>> 32));
			if (key > dist[i])
				continue;
			int c = i % n, r = i / n;
			double px = x + (c - mid) * WADE_STEP, py = y + (r - mid) * WADE_STEP;
			if (open(px, py) && boundary(px, py) > 200 && (leaving == 0 || water(px, py) != leaving)) {
				var route = new java.util.ArrayList<double[]>();
				for (int k = i; k >= 0; k = from[k])
					route.add(new double[] {x + (k % n - mid) * WADE_STEP, y + (k / n - mid) * WADE_STEP});
				java.util.Collections.reverse(route);
				return route.toArray(double[][]::new);
			}
			for (int dr = -1; dr <= 1; dr++) {
				for (int dc = -1; dc <= 1; dc++) {
					int cc = c + dc, rr = r + dr, j = rr * n + cc;
					if ((dr | dc) == 0 || cc < 0 || rr < 0 || cc >= n || rr >= n)
						continue;
					double jx = x + (cc - mid) * WADE_STEP, jy = y + (rr - mid) * WADE_STEP;
					double top = shallowest(jx, jy);
					if (top > AWASH || boundary(jx, jy) < 60)
						continue;
					float d = key + (dr != 0 && dc != 0 ? 1.4142f : 1f) * (float) (1 + 0.15 * Math.max(0, top + 45));
					if (d < dist[j]) {
						dist[j] = d;
						from[j] = i;
						push(d, j);
					}
				}
			}
		}
		return null;
	}
}

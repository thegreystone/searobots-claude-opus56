package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.BattleArea;
import se.hirt.searobots.api.PathPlanner;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.Vec3;

import java.util.List;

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
	private final PathPlanner planner;
	private final float[] peaks;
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
		planner = new PathPlanner(terrain, -85.0, 160.0, 100.0);
	}

	/** Highest ground within roughly 40-80 m. */
	double peak(double x, double y) {
		int c = (int) ((x - x0) / cell), r = (int) ((y - y0) / cell);
		if (c < 0 || r < 0 || c >= cols || r >= rows)
			return -1000;
		return peaks[r * cols + c];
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

	/** Next point to steer for on the way to a goal: the goal itself when the way is open. */
	double[] leg(Vec3 me, double gx, double gy) {
		if (peakAlong(me.x(), me.y(), gx, gy) < -75)
			return new double[] {gx, gy};
		List<Vec3> path = planner.findPath(me.x(), me.y(), gx, gy, -100);
		double[] best = null;
		for (Vec3 p : path) {
			double d = Math.hypot(p.x() - me.x(), p.y() - me.y());
			if (best == null) {
				if (d > 120)
					best = new double[] {p.x(), p.y()};
				continue;
			}
			if (peakAlong(me.x(), me.y(), p.x(), p.y()) < -70)
				best = new double[] {p.x(), p.y()};
			else
				break;
		}
		return best != null ? best : new double[] {gx, gy};
	}
}

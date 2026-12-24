package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SubmarineState;
import se.hirt.searobots.api.Vec3;

import java.util.List;

/** Fast forward simulations used to answer "can it catch me?" and "can I catch them?". */
final class Kinematics {

	static final double TORPEDO_SPEED = 23;
	private static final double TORPEDO_TURN = 0.115;
	private static final double TORPEDO_LAG = 10;
	private static final double SUB_LAG = 30;
	private static final double SURGE_ACCEL = 0.72;
	private static final double SURGE_DRAG = 0.0032;
	static final double NEVER = 1e6;

	private Kinematics() {
	}

	/** Result of one evasion rollout. */
	record Escape(double hitTime, double closest, double groundTime, double endX, double endY) {
		/** Seconds until something bad happens, NEVER if nothing does. */
		double survival() {
			return Math.min(hitTime, groundTime);
		}
	}

	/** A course to follow, as a function of where we are. */
	interface Course {
		double heading(double x, double y, double time, double heading);
	}

	static Course steady(double heading) {
		return (x, y, t, h) -> heading;
	}

	/** Follows a chain of turning points, cutting each corner by about one turning radius. */
	static Course along(double[][] path) {
		int[] next = {0};
		return (x, y, t, h) -> {
			while (next[0] < path.length - 1 && passed(path, next[0], x, y))
				next[0]++;
			return Geo.bearing(x, y, path[next[0]][0], path[next[0]][1]);
		};
	}

	private static boolean passed(double[][] path, int i, double x, double y) {
		double dx = x - path[i][0], dy = y - path[i][1];
		double d = Math.hypot(dx, dy);
		if (d < 130)
			return true;
		double ux = path[i + 1][0] - path[i][0], uy = path[i + 1][1] - path[i][1];
		return d < 420 && dx * ux + dy * uy > 0;
	}

	/** Drops the turning points already behind us. */
	static double[][] trim(double[][] path, double x, double y) {
		int i = 0;
		while (i < path.length - 1 && passed(path, i, x, y))
			i++;
		return i == 0 ? path : java.util.Arrays.copyOfRange(path, i, path.length);
	}

	/** Heading error beyond which a "slow turn" plan keeps the speed down. */
	static final double BIG_TURN = 0.9;

	/** Engine order that brings the hull to a speed and holds it there. */
	static double throttleFor(double wanted, double speed, int hp) {
		double power = 0.3 + 0.7 * Geo.sq(hp / 1000.0);
		return Geo.clamp(Geo.sq(wanted / 15) / power + 0.5 * (wanted - speed), 0, 1);
	}

	/**
	 * Rolls our own hull along a course while every enemy torpedo pursues with perfect lead.
	 *
	 * @param speed
	 *            ordered speed on the straights
	 * @param turnSpeed
	 *            ordered speed during large turns; the hull needs far less room when slow
	 */
	static Escape rollout(
		SubmarineState self, Course course, double speed, double turnSpeed, Seabed sea,
		List<ThreatBoard.Track> threats, long tick, double horizon) {
		Vec3 p = self.pose().position();
		double x = p.x(), y = p.y(), h = self.pose().heading(), r = self.velocity().angular().z(), v = self.surgeSpeed();
		int hp = self.hp();
		double power = 0.3 + 0.7 * Geo.sq(hp / 1000.0);
		int n = threats.size();
		double[] tx = new double[n], ty = new double[n], th = new double[n], fuel = new double[n];
		for (int i = 0; i < n; i++) {
			var t = threats.get(i);
			tx[i] = t.plane.x;
			ty[i] = t.plane.y;
			th[i] = Math.atan2(t.plane.vx, t.plane.vy);
			fuel[i] = t.fuelLeft(tick) + 4;
		}
		double dt = 1.0, hit = NEVER, closest = NEVER, ground = NEVER;
		for (double t = dt; t <= horizon; t += dt) {
			double max = Helm.maxTurnRate(Math.max(v, 1), hp);
			double error = Geo.turn(h, course.heading(x, y, t, h));
			double throttle = throttleFor(Math.abs(error) > BIG_TURN ? turnSpeed : speed, v, hp);
			double want = TorpedoPilot.turnProfile(error, max, 0.8 * max / SUB_LAG, 5);
			double steady = Geo.clamp(r + SUB_LAG * (want - r) / 4, -max, max);
			r += (steady - r) * dt / SUB_LAG;
			h += r * dt;
			v += (SURGE_ACCEL * power * throttle - SURGE_DRAG * v * Math.abs(v)) * dt;
			double sx = v * Math.sin(h), sy = v * Math.cos(h);
			x += sx * dt;
			y += sy * dt;
			double rise = Math.min(p.z() + Math.max(0, t - 8) * Math.max(0.8, 0.18 * v), Seabed.CEILING);
			if (sea.peak(x, y) + Seabed.CLEARANCE > rise || sea.boundary(x, y) < 130)
				ground = t;
			boolean alive = false;
			for (int i = 0; i < n; i++) {
				if (fuel[i] <= 0)
					continue;
				alive = true;
				fuel[i] -= dt;
				double dx = x - tx[i], dy = y - ty[i];
				double lead = leadTime(dx, dy, sx, sy);
				double b = Math.atan2(dx + sx * lead, dy + sy * lead);
				th[i] += Geo.clamp(Geo.turn(th[i], b), -TORPEDO_TURN * dt, TORPEDO_TURN * dt);
				double ux = TORPEDO_SPEED * Math.sin(th[i]), uy = TORPEDO_SPEED * Math.cos(th[i]);
				tx[i] += ux * dt;
				ty[i] += uy * dt;
				// Closest approach within the step, both sides moving in straight lines.
				double rx = x - tx[i], ry = y - ty[i], wx = sx - ux, wy = sy - uy;
				double back = Geo.clamp((rx * wx + ry * wy) / (wx * wx + wy * wy + 1e-9), 0, dt);
				double d = Math.hypot(rx - wx * back, ry - wy * back);
				closest = Math.min(closest, d);
				if (d < 40 && hit == NEVER)
					hit = t;
			}
			if (hit != NEVER || ground != NEVER || (n > 0 && !alive))
				break;
		}
		return new Escape(hit, closest, ground, x, y);
	}

	/** Time for a torpedo to meet a target at relative position d that moves with velocity s. */
	private static double leadTime(double dx, double dy, double sx, double sy) {
		double a = TORPEDO_SPEED * TORPEDO_SPEED - sx * sx - sy * sy;
		double b = dx * sx + dy * sy;
		return Math.min(240, (b + Math.sqrt(b * b + a * (dx * dx + dy * dy))) / a);
	}

	/**
	 * Time for a torpedo launched now to catch a target that bolts directly away once it hears the
	 * launch; NEVER if it runs dry first.
	 */
	static double catchTime(
		double ox, double oy, double heading, double ownSpeed, double x, double y, double vx, double vy, double reaction,
		double targetTop) {
		double m = catchMargin(ox, oy, heading, ownSpeed, x, y, vx, vy, reaction, targetTop);
		return m > 0 ? ENDURANCE - m / CLOSURE : NEVER;
	}

	/** From launch order to dry tanks. */
	private static final double ENDURANCE = 243;
	/** How fast a torpedo gains on a fleeing submarine (m/s). */
	private static final double CLOSURE = 8;

	/**
	 * How comfortably a shot reaches a bolting target, in metres of a tail chase: positive when the
	 * target is caught with fuel to spare, negative by the distance it stays ahead.
	 */
	static double catchMargin(
		double ox, double oy, double heading, double ownSpeed, double x, double y, double vx, double vy, double reaction,
		double targetTop) {
		double tx = ox + ownSpeed * 3 * Math.sin(heading), ty = oy + ownSpeed * 3 * Math.cos(heading), th = heading;
		double tv = Math.max(6, ownSpeed), tr = 0;
		x += vx * 3;
		y += vy * 3;
		double v = Math.hypot(vx, vy), h = Math.atan2(vx, vy), r = 0;
		double dt = 1.0;
		for (double t = 3; t < ENDURANCE; t += dt) {
			if (t >= 3 + reaction) {
				double away = Math.atan2(x - tx, y - ty);
				double max = Helm.maxTurnRate(Math.max(3, v), 1000);
				double want = TorpedoPilot.turnProfile(Geo.turn(h, away), max, 0.8 * max / SUB_LAG, 4);
				double steady = Geo.clamp(r + SUB_LAG * (want - r) / 3, -max, max);
				r += (steady - r) * dt / SUB_LAG;
				h += r * dt;
				v += (SURGE_ACCEL * Geo.sq(targetTop / 15) - SURGE_DRAG * v * v) * dt;
			}
			double sx = v * Math.sin(h), sy = v * Math.cos(h);
			x += sx * dt;
			y += sy * dt;
			double dx = x - tx, dy = y - ty;
			double lead = leadTime(dx, dy, sx, sy);
			double b = Math.atan2(dx + sx * lead, dy + sy * lead);
			double top = TORPEDO_TURN * Geo.sq(Math.min(1, tv / 17));
			double wantTurn = TorpedoPilot.turnProfile(Geo.turn(th, b), top, 0.75 * top / TORPEDO_LAG, 3);
			tr += (Geo.clamp(tr + TORPEDO_LAG * (wantTurn - tr) / 1.5, -top, top) - tr) * dt / TORPEDO_LAG;
			th += tr * dt;
			tv += (3.97 - 0.0075 * tv * tv) * dt;
			tv = Math.min(tv, TORPEDO_SPEED);
			tx += tv * Math.sin(th) * dt;
			ty += tv * Math.cos(th) * dt;
			if (Math.hypot(x - tx, y - ty) < 40)
				return Math.max(0.1, (ENDURANCE - t) * CLOSURE);
		}
		return -Math.hypot(x - tx, y - ty);
	}
}

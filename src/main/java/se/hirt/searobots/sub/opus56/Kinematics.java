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

	/**
	 * Rolls our own hull forward on a new heading while every enemy torpedo pursues with perfect
	 * lead.
	 */
	static Escape rollout(
		SubmarineState self, double heading, double throttle, Seabed sea, List<ThreatBoard.Track> threats, long tick,
		double horizon) {
		return rollout(self, heading, NEVER, heading, throttle, sea, threats, tick, horizon);
	}

	/** As above, but changes to a second heading after {@code switchTime} seconds. */
	static Escape rollout(
		SubmarineState self, double first, double switchTime, double second, double throttle, Seabed sea,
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
			fuel[i] = t.fuelLeft(tick) + 8;
		}
		double dt = 1.0, hit = NEVER, closest = NEVER, ground = NEVER;
		for (double t = dt; t <= horizon; t += dt) {
			double max = Helm.maxTurnRate(Math.max(v, 1), hp);
			double want = TorpedoPilot.turnProfile(Geo.turn(h, t < switchTime ? first : second), max, 0.8 * max / SUB_LAG, 5);
			double steady = Geo.clamp(r + SUB_LAG * (want - r) / 4, -max, max);
			r += (steady - r) * dt / SUB_LAG;
			h += r * dt;
			v += (SURGE_ACCEL * power * throttle - SURGE_DRAG * v * Math.abs(v)) * dt;
			double sx = v * Math.sin(h), sy = v * Math.cos(h);
			x += sx * dt;
			y += sy * dt;
			if (ground == NEVER) {
				double rise = Math.min(p.z() + Math.max(0, t - 8) * Math.max(0.8, 0.18 * v), Seabed.CEILING);
				if (sea.peak(x, y) + Seabed.CLEARANCE > rise || sea.boundary(x, y) < 130)
					ground = t;
			}
			boolean alive = false;
			for (int i = 0; i < n; i++) {
				if (fuel[i] <= 0)
					continue;
				alive = true;
				fuel[i] -= dt;
				double dx = x - tx[i], dy = y - ty[i];
				double lead = Math.min(40, Math.hypot(dx, dy) / TORPEDO_SPEED);
				double b = Math.atan2(dx + sx * lead, dy + sy * lead);
				th[i] += Geo.clamp(Geo.turn(th[i], b), -TORPEDO_TURN * dt, TORPEDO_TURN * dt);
				tx[i] += TORPEDO_SPEED * Math.sin(th[i]) * dt;
				ty[i] += TORPEDO_SPEED * Math.cos(th[i]) * dt;
				double d = Math.hypot(x - tx[i], y - ty[i]);
				closest = Math.min(closest, d);
				if (d < 45 && hit == NEVER)
					hit = t;
			}
			if (hit != NEVER || ground != NEVER || (n > 0 && !alive))
				break;
		}
		return new Escape(hit, closest, ground, x, y);
	}

	/**
	 * Time for a torpedo launched now to catch a target that bolts directly away once it hears the
	 * launch; NEVER if it runs dry first.
	 */
	static double catchTime(
		double ox, double oy, double heading, double ownSpeed, double x, double y, double vx, double vy, double reaction,
		double targetTop) {
		double tx = ox + ownSpeed * 3 * Math.sin(heading), ty = oy + ownSpeed * 3 * Math.cos(heading), th = heading;
		double tv = Math.max(6, ownSpeed), tr = 0;
		x += vx * 3;
		y += vy * 3;
		double v = Math.hypot(vx, vy), h = Math.atan2(vx, vy), r = 0;
		double dt = 1.0;
		for (double t = 3; t < 243; t += dt) {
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
			double lead = Math.min(200, Math.hypot(dx, dy) / (TORPEDO_SPEED - 0.5 * v));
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
				return t;
		}
		return NEVER;
	}
}

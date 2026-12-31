package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SubmarineState;
import se.hirt.searobots.api.Vec3;

import java.util.List;

/** Fast forward simulations used to answer "can it catch me?" and "can I catch them?". */
final class Kinematics {

	static final double TORPEDO_SPEED = 23;
	private static final double TORPEDO_TURN = 0.115;
	private static final double STEP_SIN = Math.sin(TORPEDO_TURN), STEP_COS = Math.cos(TORPEDO_TURN);
	private static final double TORPEDO_LAG = 10;
	private static final double SUB_LAG = 30;
	private static final double SURGE_ACCEL = 0.72;
	private static final double SURGE_DRAG = 0.0032;
	static final double NEVER = 1e6;

	private Kinematics() {
	}

	/**
	 * Result of one evasion rollout.
	 *
	 * @param border
	 *            whether {@code groundTime} is about leaving the arena rather than about the seabed; that
	 *            may also be what follows an expected hit
	 * @param edge
	 *            how close we come to the edge of the arena
	 * @param veil
	 *            the longest time that ground hides us from the pursuers, in seconds; for several of them the
	 *            one it works least well for counts
	 */
	record Escape(
		double hitTime, double closest, double groundTime, boolean border, double edge, double veil,
		double endX, double endY, boolean ambush) {
		/** Seconds until something bad happens, NEVER if nothing does. */
		double survival() {
			return Math.min(hitTime, groundTime);
		}
	}

	/** Distance to keep from the edge of the arena. */
	private static final double BORDER = 130;
	/** Anything higher than this we cannot pass over even at our shallowest. */
	private static final double PASSABLE = -32;

	/** Pursuer distances at which laying an interceptor in its path works out. */
	private static final double AMBUSH_NEAR = 340, AMBUSH_FAR = 620;
	/** Seconds between checks whether pursuers can see us. */
	private static final int LOOK = 4;
	/** Cosine of the angle between our course and that of a pursuer up to 40 degrees off our stern. */
	private static final double ASTERN = 0.965;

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
		double d = Geo.dist(dx, dy);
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

	/** Speed for the tightest turns; the hull turns no tighter when slower, only later. */
	static final double TIGHT_TURN = 6.5;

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
		double x = p.x(), y = p.y(), z = p.z(), h = self.pose().heading(), r = self.velocity().angular().z();
		double v = self.surgeSpeed();
		int hp = self.hp();
		double power = 0.3 + 0.7 * Geo.sq(hp / 1000.0);
		int n = threats.size();
		// Position, direction of travel and fuel of every pursuer.
		double[] tx = new double[n], ty = new double[n], ux = new double[n], uy = new double[n], fuel = new double[n];
		double[] pace = new double[n], drop = new double[n];
		int[] spell = new int[n], hidden = new int[n];
		for (int i = 0; i < n; i++) {
			var t = threats.get(i);
			tx[i] = t.plane.x;
			ty[i] = t.plane.y;
			double w = Geo.dist(t.plane.vx, t.plane.vy);
			ux[i] = w < 0.1 ? 0 : t.plane.vx / w;
			uy[i] = w < 0.1 ? 1 : t.plane.vy / w;
			fuel[i] = t.fuelLeft(tick) + 4;
			pace[i] = t.pace();
			drop[i] = Double.isFinite(t.depth.pos) && t.pings > 0
					? (t.depth.pos - z) / Math.max(300, Geo.dist(tx[i] - x, ty[i] - y)) : 0;
		}
		double hit = NEVER, closest = NEVER, ground = NEVER, ended = 0;
		double straight = Math.abs(r) < 0.012 ? 8 : 0, chance = -1;
		boolean ambush = false;
		// Already somewhere tighter than we like: what counts then is getting out of there.
		boolean tight = shoal(sea, x, y, z), border = false;
		double margin = sea.boundary(x, y);
		margin = margin < BORDER ? Geo.clamp(margin - 30, 15, 60) : BORDER;
		double skim = NEVER;
		// One-second steps throughout.
		for (double t = 1; t <= horizon; t++) {
			ended = t;
			double max = Helm.maxTurnRate(Math.max(v, 1), hp);
			double error = Geo.turn(h, course.heading(x, y, t, h));
			double throttle = throttleFor(Math.abs(error) > BIG_TURN ? turnSpeed : speed, v, hp);
			double want = TorpedoPilot.turnProfile(error, max, 0.8 * max / SUB_LAG, 5);
			double steady = Geo.clamp(r + SUB_LAG * (want - r) / 4, -max, max);
			r += (steady - r) / SUB_LAG;
			h += r;
			v += SURGE_ACCEL * power * throttle - SURGE_DRAG * v * Math.abs(v);
			double sx = v * Math.sin(h), sy = v * Math.cos(h);
			x += sx;
			y += sy;
			double rise = Math.min(z + Math.max(0, t - 8) * Math.max(0.8, 0.18 * v), Seabed.CEILING);
			if (!shoal(sea, x, y, rise))
				tight = false;
			else if (!tight || t > 45 || sea.peak(x, y) > PASSABLE)
				ground = t;
			double edge = sea.boundary(x, y);
			if (t > 10)
				skim = Math.min(skim, edge);
			if (edge > BORDER) {
				margin = BORDER;
			} else if (edge < margin) {
				ground = t;
				border = true;
			}
			boolean alive = false;
			double nearest = NEVER, behind = 0;
			for (int i = 0; i < n && hit == NEVER; i++) {
				if (fuel[i] <= 0)
					continue;
				alive = true;
				fuel[i]--;
				double dx = x - tx[i], dy = y - ty[i];
				double lead = leadTime(dx, dy, sx, sy, pace[i]);
				double gx = dx + sx * lead, gy = dy + sy * lead, g = Geo.dist(gx, gy) + 1e-9;
				gx /= g;
				gy /= g;
				// Sine of the angle still to turn; positive to the right.
				double side = gx * uy[i] - gy * ux[i];
				if (gx * ux[i] + gy * uy[i] > 0 && Math.abs(side) <= STEP_SIN) {
					ux[i] = gx;
					uy[i] = gy;
				} else {
					double s = side < 0 ? -STEP_SIN : STEP_SIN, a = ux[i];
					ux[i] = a * STEP_COS + uy[i] * s;
					uy[i] = uy[i] * STEP_COS - a * s;
				}
				double wx = pace[i] * ux[i], wy = pace[i] * uy[i];
				tx[i] += wx;
				ty[i] += wy;
				// Closest approach within the step, both sides moving in straight lines.
				double rx = x - tx[i], ry = y - ty[i];
				wx = sx - wx;
				wy = sy - wy;
				double back = Geo.clamp((rx * wx + ry * wy) / (wx * wx + wy * wy + 1e-9), 0, 1);
				double d = Geo.dist(rx - wx * back, ry - wy * back);
				closest = Math.min(closest, d);
				if (d < nearest) {
					nearest = d;
					behind = (ux[i] * sx + uy[i] * sy) / Math.max(1, Math.abs(v));
				}
				if (d < 40 && hit == NEVER)
					hit = t;
				if (t % LOOK == 0 && hit == NEVER) {
					// Its depth approaches ours in step with the range.
					spell[i] = d > 250 && !sea.sees(x, y, rise, tx[i], ty[i], Math.min(-5, rise + drop[i] * d)) ? spell[i] + LOOK : 0;
					hidden[i] = Math.max(hidden[i], spell[i]);
				}
			}
			// A straight stretch with the pursuer at the right distance is room for an interceptor.
			straight = Math.abs(r) < 0.012 ? straight + 1 : 0;
			if (straight == 0)
				chance = -1;
			else if (chance < 0 && straight >= 10 && nearest > AMBUSH_NEAR && nearest < AMBUSH_FAR && behind > ASTERN)
				chance = t;
			ambush |= chance >= 0 && t > chance + 32;
			// Most expected hits turn out to be near misses, and then it matters where we were heading.
			if (hit != NEVER) {
				if (ground != NEVER && !border)
					ground = NEVER;
				if (t >= 45 || border)
					break;
				continue;
			}
			// The last pursuer running dry is not the end: we still have to go somewhere.
			if (ground != NEVER || (n > 0 && !alive && t >= 60))
				break;
		}
		// Surviving the torpedoes is no use if we end up in front of a wall.
		if (n > 0 && hit == NEVER && ground == NEVER && !wayOut(x, y, h, r, v, hp, sea)) {
			ground = ended;
			border = sea.boundary(x, y) < 500;
		}
		int veil = n == 0 ? 0 : 1000;
		for (int h1 : hidden)
			veil = Math.min(veil, h1);
		return new Escape(hit, closest, ground, border, skim, veil, x, y, ambush);
	}

	/**
	 * Ground we cannot climb over or are about to touch, or the edge of the arena. The depth keeper
	 * normally leaves more room than this; being a metre short of its margin is not a collision.
	 */
	static boolean blocked(Seabed sea, double x, double y, double depth) {
		return shoal(sea, x, y, depth) || sea.boundary(x, y) < BORDER;
	}

	private static boolean shoal(Seabed sea, double x, double y, double depth) {
		double top = sea.peak(x, y);
		return top + Seabed.CLEARANCE > Seabed.CEILING || top + 11 > depth;
	}

	/** Is there room to back up for the next minute while the bow swings to a new heading? */
	static boolean canBack(SubmarineState self, double toward, Seabed sea) {
		Vec3 p = self.pose().position();
		double x = p.x(), y = p.y(), h = self.pose().heading(), v = self.surgeSpeed();
		boolean tight = shoal(sea, x, y, p.z());
		for (int t = 0; t < 60; t++) {
			double edge = sea.boundary(x, y);
			v = Math.max(-2.5, v - 0.15);
			double turn = v < 0 ? Helm.maxTurnRate(v, self.hp()) : 0;
			h += Geo.clamp(Geo.turn(h, toward), -turn, turn);
			x += v * Math.sin(h);
			y += v * Math.cos(h);
			// Near the border any way back inside is a good one.
			if (v < 0 && sea.boundary(x, y) < Math.min(130, edge))
				return false;
			if (!shoal(sea, x, y, p.z()))
				tight = false;
			else if (!tight || t > 45 || sea.peak(x, y) + 8 > Math.max(p.z(), Seabed.CEILING))
				return false;
		}
		return true;
	}

	/** Seconds until we touch something, sailing slowly ahead or astern with the rudder hard over towards a heading. */
	static int room(SubmarineState self, double toward, double speed, Seabed sea) {
		Vec3 p = self.pose().position();
		double x = p.x(), y = p.y(), h = self.pose().heading(), v = self.surgeSpeed(), z = Math.max(p.z(), -50);
		boolean tight = shoal(sea, x, y, z);
		for (int t = 0; t < 60; t++) {
			double edge = sea.boundary(x, y);
			v += Geo.clamp(speed - v, -0.15, 0.15);
			double turn = Helm.maxTurnRate(v, self.hp());
			h += Geo.clamp(Geo.turn(h, toward), -turn, turn);
			x += v * Math.sin(h);
			y += v * Math.cos(h);
			if (sea.boundary(x, y) < Math.min(110, edge))
				return t;
			if (!shoal(sea, x, y, z))
				tight = false;
			else if (!tight || t > 45)
				return t;
		}
		return 60;
	}

	/** Can we run straight for that long and still turn away from whatever is ahead afterwards? */
	static boolean canHold(SubmarineState self, double heading, double seconds, Seabed sea) {
		Vec3 p = self.pose().position();
		double v = self.surgeSpeed();
		for (double t = 1; t <= seconds; t++) {
			double rise = Math.min(p.z() + Math.max(0, t - 8) * Math.max(0.8, 0.18 * v), Seabed.CEILING);
			double x = p.x() + v * t * Math.sin(heading), y = p.y() + v * t * Math.cos(heading);
			if (blocked(sea, x, y, rise))
				return false;
		}
		double x = p.x() + v * seconds * Math.sin(heading), y = p.y() + v * seconds * Math.cos(heading);
		if (wayOut(x, y, heading, 0, v, self.hp(), sea))
			return true;
		// Stopping will do as well: from full speed that takes some 270 m.
		for (double d = 30; d <= 90 + 14 * v; d += 30) {
			if (blocked(sea, x + d * Math.sin(heading), y + d * Math.cos(heading), Seabed.CEILING))
				return false;
		}
		return true;
	}

	/** Is there any course that keeps us off the rocks and inside the arena for the next minute? */
	private static boolean wayOut(double x0, double y0, double h0, double r0, double v0, int hp, Seabed sea) {
		for (int k = 0; k < 11; k++) {
			double goal = h0 + (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Math.PI / 5;
			double x = x0, y = y0, h = h0, r = r0, v = v0;
			boolean open = true;
			for (int t = 0; t < 60 && open; t++) {
				double max = Helm.maxTurnRate(Math.max(v, 1), hp);
				if (t < 4) {
					// Decisions take a moment.
					x += v * Math.sin(h);
					y += v * Math.cos(h);
					continue;
				}
				// Half a circle can be turned either way.
				double error = k == 10 ? -Math.PI + Math.abs(Geo.turn(h0, h)) : Geo.turn(h, goal);
				double want = TorpedoPilot.turnProfile(error, max, 0.8 * max / SUB_LAG, 5);
				r += (Geo.clamp(r + SUB_LAG * (want - r) / 4, -max, max) - r) / SUB_LAG;
				h += r;
				v += SURGE_ACCEL * throttleFor(TIGHT_TURN, v, hp) - SURGE_DRAG * v * Math.abs(v);
				x += v * Math.sin(h);
				y += v * Math.cos(h);
				open = !blocked(sea, x, y, Seabed.CEILING);
			}
			if (open)
				return true;
		}
		return false;
	}

	/** Time for a torpedo to meet a target at relative position d that moves with velocity s. */
	static double leadTime(double dx, double dy, double sx, double sy) {
		return leadTime(dx, dy, sx, sy, TORPEDO_SPEED);
	}

	private static double leadTime(double dx, double dy, double sx, double sy, double speed) {
		double a = Math.max(20, speed * speed - sx * sx - sy * sy);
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
		double v = Geo.dist(vx, vy), h = Math.atan2(vx, vy), r = 0;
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
			if (Geo.dist(x - tx, y - ty) < 40)
				return Math.max(0.1, (ENDURANCE - t) * CLOSURE);
		}
		return -Geo.dist(x - tx, y - ty);
	}

	/** Course and speed an interceptor should hold. */
	record Order(double heading, double speed) {
	}

	/** How far an interceptor dips below (or rises above) its own submarine to let it pass. */
	static final double DIP = 22;

	/**
	 * Guidance of an interceptor. It leaves the tube ahead of a submarine that is faster than an
	 * idling torpedo, so it first dips out of the way and lets the submarine pass overhead. Then it
	 * settles on the pursuer's line and idles until it is overtaken.
	 *
	 * @param astern
	 *            how far we have dropped back behind our submarine's centre
	 * @param clear
	 *            true once we are well below or above it
	 * @param course
	 *            direction the pursuer runs in
	 * @param offset
	 *            our distance to the right of the pursuer's line
	 */
	static Order ambush(double astern, boolean clear, double course, double offset) {
		if (astern < 46)
			return new Order(course - Geo.clamp(offset / 110, -0.5, 0.5), clear ? 6 : 16);
		return new Order(course - Geo.clamp(offset / 75, -0.7, 0.7), Math.abs(offset) > 30 ? 13 : 8);
	}

	static double torpedoThrottle(double wanted, double speed) {
		return Geo.clamp(Geo.sq(wanted / TORPEDO_SPEED) + 0.5 * (wanted - speed), 0, 1);
	}

	/** How an ambush would go: when the pursuer passes, how close, and how far away we are then. */
	record Meeting(double time, double miss, double gap) {
	}

	/** Lays an ambush, launched now, for a torpedo at (ex, ey) moving at a constant velocity. */
	static Meeting meeting(
		double ox, double oy, double ovx, double ovy, double heading, double ex, double ey, double evx, double evy) {
		double speed = Geo.dist(ovx, ovy), sub = Math.atan2(ovx, ovy);
		double tx = ox + speed * 3 * Math.sin(heading) + 35 * Math.sin(heading);
		double ty = oy + speed * 3 * Math.cos(heading) + 35 * Math.cos(heading);
		double th = heading, tv = Math.max(6, speed), tr = 0, dt = 0.5;
		double course = Math.atan2(evx, evy), us = Math.sin(course), uc = Math.cos(course);
		double x = ex, y = ey, t = 3;
		for (; t < 90; t += dt) {
			x = ex + evx * t;
			y = ey + evy * t;
			double dx = tx - x, dy = ty - y;
			if (dx * us + dy * uc <= 0)
				break;
			double astern = (ox + ovx * t - tx) * Math.sin(sub) + (oy + ovy * t - ty) * Math.cos(sub);
			var order = ambush(astern, t > 8.5, course, dx * uc - dy * us);
			double top = TORPEDO_TURN * Geo.sq(Math.min(1, tv / 8));
			double want = TorpedoPilot.turnProfile(Geo.turn(th, order.heading), top, 0.75 * top / TORPEDO_LAG, 2);
			tr += (Geo.clamp(tr + TORPEDO_LAG * (want - tr), -top, top) - tr) * dt / TORPEDO_LAG;
			th += tr * dt;
			tv += (3.97 * torpedoThrottle(order.speed, tv) - 0.0075 * tv * tv) * dt;
			tx += tv * Math.sin(th) * dt;
			ty += tv * Math.cos(th) * dt;
		}
		return new Meeting(t, Geo.dist(tx - x, ty - y), Geo.dist(tx - ox - ovx * t, ty - oy - ovy * t));
	}

	/** Seconds until a torpedo at full speed can meet something at relative position d with velocity w. */
	static double meetTime(double dx, double dy, double wx, double wy) {
		double a = TORPEDO_SPEED * TORPEDO_SPEED - wx * wx - wy * wy;
		double b = dx * wx + dy * wy, root = Math.sqrt(Math.max(0, b * b + a * (dx * dx + dy * dy)));
		// Two forms of the same root; each loses its digits on the other side of zero.
		return Math.min(120, b < 0 ? (dx * dx + dy * dy) / (root - b) : (b + root) / Math.max(a, 0.5));
	}

	/** How it would go if an interceptor launched now flew straight at an oncoming torpedo. */
	static Meeting encounter(
		double ox, double oy, double ovx, double ovy, double heading, double ex, double ey, double evx, double evy) {
		double speed = Geo.dist(ovx, ovy);
		double tx = ox + (speed * 3 + 35) * Math.sin(heading), ty = oy + (speed * 3 + 35) * Math.cos(heading);
		double th = heading, tv = Math.max(6, speed), tr = 0, dt = 0.5, best = 1e9, t = 3;
		for (; t < 60; t += dt) {
			double dx = ex + evx * t - tx, dy = ey + evy * t - ty;
			double wx = evx - tv * Math.sin(th), wy = evy - tv * Math.cos(th);
			double left = -(dx * wx + dy * wy) / (wx * wx + wy * wy + 1e-9);
			if (left < dt && Geo.dist(dx, dy) < 200) {
				best = Geo.dist(dx + wx * left, dy + wy * left);
				break;
			}
			double wait = meetTime(dx, dy, evx, evy);
			double goal = Math.atan2(dx + evx * wait, dy + evy * wait);
			double top = TORPEDO_TURN * Geo.sq(Math.min(1, tv / 12));
			double want = TorpedoPilot.turnProfile(Geo.turn(th, goal), top, 0.75 * top / TORPEDO_LAG, 2);
			tr += (Geo.clamp(tr + TORPEDO_LAG * (want - tr), -top, top) - tr) * dt / TORPEDO_LAG;
			th += tr * dt;
			tv = Math.min(TORPEDO_SPEED, tv + (3.97 - 0.0075 * tv * tv) * dt);
			tx += tv * Math.sin(th) * dt;
			ty += tv * Math.cos(th) * dt;
		}
		return new Meeting(t, best, Geo.dist(tx - ox - ovx * t, ty - oy - ovy * t));
	}
}

package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.ExplosionEvent;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks every torpedo in the water, ours and theirs. Sonar does not say who fired a torpedo, but we
 * know when and where we fired and how our own torpedoes steer, so each of ours is dead-reckoned
 * from its launch and claims the contacts that fit. Whatever is left over is hostile.
 */
final class ThreatBoard {

	static final double FUEL_SECONDS = 240;
	/** What a torpedo makes in a long chase, small corrections included. */
	private static final double CRUISE = 22.8;

	/** Position and velocity of something running straight. */
	record Line(double x, double y, double z, double vx, double vy, double vz, double sigma) {

		/**
		 * The same torpedo's line as it will be after {@code time} seconds, extrapolated back to now.
		 * Some torpedoes aim ahead of their target and run straight; others keep their nose on it and
		 * curve in behind. The present heading tells which kind this is.
		 */
		Line bend(double mx, double my, double mvx, double mvy, double time) {
			double speed = Math.hypot(vx, vy), h = Math.atan2(vx, vy);
			double sight = Math.atan2(mx - x, my - y), ahead = lead(x, y, mx, my, mvx, mvy);
			double full = Geo.turn(sight, ahead);
			double share = Math.abs(full) < 0.05 ? 1 : Geo.clamp(Geo.turn(sight, h) / full, 0, 1);
			double px = x, py = y, wx = vx, wy = vy, dt = 0.25;
			for (double t = 0; t < time; t += dt) {
				double cx = mx + mvx * t, cy = my + mvy * t;
				if (Math.hypot(cx - px, cy - py) < 60)
					break;
				double b = Math.atan2(cx - px, cy - py);
				double course = b + share * Geo.turn(b, lead(px, py, cx, cy, mvx, mvy));
				wx = speed * Math.sin(course);
				wy = speed * Math.cos(course);
				px += wx * dt;
				py += wy * dt;
			}
			return new Line(px - wx * time, py - wy * time, z, wx, wy, vz, sigma);
		}

		/** The same line, but arriving at a given depth. */
		Line reaching(double depth, double time) {
			return new Line(x, y, z, vx, vy, (Math.min(-3, depth) - z) / Math.max(1, time), sigma);
		}

		private static double lead(double x, double y, double mx, double my, double mvx, double mvy) {
			double dx = mx - x, dy = my - y, t = Kinematics.leadTime(dx, dy, mvx, mvy);
			return Math.atan2(dx + mvx * t, dy + mvy * t);
		}
	}

	static final class Track {
		final boolean own;
		final PlanarFilter plane = new PlanarFilter(3.0);
		final AxisFilter depth = new AxisFilter(1.0);
		long born;
		long lastHeard;
		long lastPing = -1;
		int pings;
		/** Pings in a row that found nothing where this torpedo should be. */
		private int missed;
		private boolean matched;
		/** Every echo so far, for fitting a straight line. */
		private final List<Echo> echoes = new ArrayList<>();
		/** For one of our interceptors: the torpedo it was sent to meet. */
		Track prey;
		/** When we last sent an interceptor at this one, and when it should get there. */
		long screenedUntil = -1;
		/** Course and speed of one of our own, as we expect its guidance to steer it. */
		private double course, speed;

		Track(boolean own, long born) {
			this.own = own;
			this.born = born;
			this.lastHeard = born;
		}

		double fuelLeft(long tick) {
			return FUEL_SECONDS - (tick - born) / 50.0;
		}

		/**
		 * Straight-line motion since a given tick, assuming a torpedo at cruise speed on a collision
		 * course with a target moving at (vx, vy). Null when there are too few echoes.
		 */
		Line line(long since, long now, Vec3 me, double vx, double vy) {
			PlanarFilter fit = null;
			double course = Double.NaN;
			// The known speed only constrains the direction we expect, so refine that direction first.
			for (int pass = 0; pass < 3; pass++) {
				fit = fit(since, now, me, vx, vy, course);
				if (fit == null)
					return null;
				course = Math.atan2(fit.vx, fit.vy);
			}
			// Seconds ahead, a small error in speed moves the meeting point more than anything else.
			double v = cruise() / Math.hypot(fit.vx, fit.vy);
			fit.vx *= v;
			fit.vy *= v;
			double slope = 0, weight = 0;
			for (Echo e : echoes) {
				if (e.tick >= since) {
					slope = 0.8 * slope + e.slope;
					weight = 0.8 * weight + 1;
				}
			}
			// On a collision course the height difference shrinks in step with the range.
			double dx = me.x() - fit.x, dy = me.y() - fit.y;
			double rise = slope / weight * Math.hypot(dx, dy);
			double left = Math.max(3, Kinematics.leadTime(dx, dy, vx, vy));
			return new Line(fit.x, fit.y, me.z() + rise, fit.vx, fit.vy, -rise / left, fit.positionSigma());
		}

		/** Speed through a long chase; most torpedoes run flat out, some do not. */
		private double cruise() {
			int n = echoes.size();
			double way = 0, time = 0;
			for (int i = n - 1; i >= 4 && time < 100; i -= 4) {
				Echo a = echoes.get(i - 4), b = echoes.get(i);
				way += Math.hypot(b.x - a.x, b.y - a.y);
				time += (b.tick - a.tick) / 50.0;
			}
			return time > 45 && way / time < 20.5 ? way / time : CRUISE;
		}

		private PlanarFilter fit(long since, long now, Vec3 me, double vx, double vy, double course) {
			PlanarFilter fit = null;
			long last = 0;
			int n = 0;
			for (Echo e : echoes) {
				if (e.tick < since)
					continue;
				if (fit == null) {
					double b = course;
					if (Double.isNaN(b)) {
						double back = (now - e.tick) / 50.0;
						double dx = me.x() - vx * back - e.x, dy = me.y() - vy * back - e.y;
						double lead = Kinematics.leadTime(dx, dy, vx, vy);
						b = Math.atan2(dx + vx * lead, dy + vy * lead);
					}
					fit = new PlanarFilter(0.004);
					fit.initPolar(e.x, e.y, CRUISE * Math.sin(b), CRUISE * Math.cos(b), e.bearing, e.sr, e.sc, 2.5);
					fit.speed(CRUISE, 0.25, 0, 0);
				} else {
					fit.predict((e.tick - last) / 50.0);
					fit.fix(e.x, e.y, e.bearing, e.sr, e.sc);
				}
				last = e.tick;
				n++;
			}
			if (n < 2)
				return null;
			fit.predict((now - last) / 50.0);
			return fit;
		}

		/** Speed over the last few echoes; NaN when it cannot be told. */
		private double recentSpeed(int steps) {
			int n = echoes.size();
			if (n <= steps)
				return Double.NaN;
			Echo a = echoes.get(n - 1 - steps), b = echoes.get(n - 1);
			double dt = (b.tick - a.tick) / 50.0;
			return dt < 4 * steps ? Double.NaN : Math.hypot(b.x - a.x, b.y - a.y) / dt;
		}

		/** True once it no longer moves like a running torpedo: disabled or out of fuel. */
		boolean dead() {
			if (recentSpeed(2) < 6)
				return true;
			// One of our interceptors went off beside it just now: believe the first sign of success.
			return screenedUntil >= 0 && lastPing > screenedUntil - 150 && recentSpeed(1) < 7;
		}

		double distance(Vec3 p) {
			return Math.hypot(Math.hypot(plane.x - p.x(), plane.y - p.y()), depth.pos - p.z());
		}
	}

	final List<Track> tracks = new ArrayList<>();
	/** Enemy torpedoes we lost contact with but which may still be running. */
	private final List<Track> ghosts = new ArrayList<>();
	private long pingTick = -1;
	private int enemyLaunches;

	/** Tell the board that we ordered a launch this tick. */
	void ownLaunch(long tick, Vec3 me, double heading, double ownSpeed, Track prey) {
		var t = new Track(true, tick);
		t.prey = prey;
		t.course = heading;
		t.speed = ownSpeed;
		t.plane.init(me.x() + 40 * Math.sin(heading), me.y() + 40 * Math.cos(heading), 0, 0, 100, 100, 0, 4);
		t.depth.init(me.z(), 0, 8, 2);
		tracks.add(t);
	}

	/** Tell the board that a ping went out this tick. */
	void pinged(long tick) {
		pingTick = tick;
	}

	/** A torpedo that would be in the water had the enemy fired from (x, y) this moment. */
	static Track hypothetical(double x, double y, Vec3 me, long tick) {
		var t = new Track(false, tick);
		double b = Geo.bearing(x, y, me.x(), me.y());
		t.plane.init(x, y, 20 * Math.sin(b), 20 * Math.cos(b), 1, 1, 0, 1);
		return t;
	}

	/** Lowest plausible number of torpedoes the enemy has fired so far. */
	int enemyLaunches() {
		return enemyLaunches;
	}

	List<Track> enemy() {
		var out = new ArrayList<Track>();
		for (Track t : tracks) {
			if (!t.own && !t.dead())
				out.add(t);
		}
		return out;
	}

	/** Our torpedoes on their way to the enemy submarine. */
	int ownRunning() {
		int n = 0;
		for (Track t : tracks) {
			if (t.own && t.prey == null)
				n++;
		}
		return n;
	}

	void update(SubmarineInput in, TargetTracker target) {
		long tick = in.tick();
		double dt = in.deltaTimeSeconds();
		var self = in.self();
		Vec3 me = self.pose().position();
		for (Track t : tracks) {
			t.matched = false;
			if (t.own)
				steerOwn(t, target, tick, dt);
			t.plane.predict(dt);
			t.depth.predict(dt);
			t.depth.pos = Geo.clamp(t.depth.pos, -600, 0);
			if (!t.own && (t.pings < 2 || tick - t.lastHeard > 350))
				chase(t, me);
		}
		for (ExplosionEvent e : in.explosionEvents())
			removeNearest(me.x() + e.rangeMetres() * Math.sin(e.bearing()),
					me.y() + e.rangeMetres() * Math.cos(e.bearing()), e.ownTorpedo());
		associatePassive(in, target, me, tick);
		associateActive(in, target, me, tick);
		if (pingTick >= 0 && tick - pingTick == 5) {
			for (Track t : tracks) {
				if (t.lastPing < pingTick)
					t.missed++;
			}
		}
		tracks.removeIf(t -> {
			if (t.fuelLeft(tick) < -15)
				return true;
			// Silence far away proves nothing: a ridge may be hiding it.
			boolean lost = !t.own && tick - t.lastHeard > 1000 && t.missed > 5 && t.distance(me) < 700;
			if (lost)
				ghosts.add(t);
			return lost;
		});
		ghosts.removeIf(t -> t.fuelLeft(tick) < -15);
	}

	/** Registers a new enemy torpedo, unless it is one we had merely lost sight of. */
	private void enlist(Track t, long tick) {
		Track old = null;
		for (Track g : ghosts) {
			double gone = (tick - g.lastHeard) / 50.0;
			if (Math.hypot(g.plane.x - t.plane.x, g.plane.y - t.plane.y) < 500 + 30 * gone)
				old = g;
		}
		if (old != null) {
			ghosts.remove(old);
			t.born = old.born;
		} else {
			enemyLaunches++;
		}
	}

	/** Moves the expected course of one of our own torpedoes towards the target. */
	private static void steerOwn(Track t, TargetTracker target, long tick, double dt) {
		double age = (tick - t.born) / 50.0;
		if (t.prey != null) {
			// Interceptors keep our course and drop back.
			if (age > 7)
				t.speed = Math.max(8, t.speed - 0.0075 * t.speed * t.speed * dt);
		} else if (age > 3) {
			t.speed += (3.97 - 0.0075 * t.speed * t.speed) * dt;
			if (target.valid()) {
				double dx = target.plane.x - t.plane.x, dy = target.plane.y - t.plane.y;
				double lead = Math.hypot(dx, dy) / 23;
				double turn = Geo.turn(t.course, Math.atan2(dx + target.plane.vx * lead, dy + target.plane.vy * lead));
				double top = 0.115 * Math.min(1, (age - 3) / 12);
				t.course = Geo.wrap(t.course + Geo.clamp(turn * 0.5, -top, top) * dt);
			}
		}
		t.plane.vx = t.speed * Math.sin(t.course);
		t.plane.vy = t.speed * Math.cos(t.course);
	}

	/** How far one of our own may be from where we think it is. */
	private static double slack(Track t, long tick) {
		return 70 + 7 * Math.min(60, (tick - t.lastHeard) / 50.0);
	}

	/** Without fresh echoes, assume an enemy torpedo runs straight at us at full speed. */
	private static void chase(Track t, Vec3 me) {
		double b = Math.atan2(me.x() - t.plane.x, me.y() - t.plane.y);
		t.plane.vx = 22 * Math.sin(b);
		t.plane.vy = 22 * Math.cos(b);
	}

	private void associatePassive(SubmarineInput in, TargetTracker target, Vec3 me, long tick) {
		var self = in.self();
		for (SonarContact c : in.sonarContacts()) {
			if (c.classification() != SonarContact.Classification.TORPEDO)
				continue;
			Track best = null;
			double bestError = Double.MAX_VALUE;
			for (Track t : tracks) {
				if (t.matched)
					continue;
				double d = Math.max(20, Math.hypot(t.plane.x - me.x(), t.plane.y - me.y()));
				double e = Math.abs(Geo.turn(Geo.bearing(me.x(), me.y(), t.plane.x, t.plane.y), c.bearing()));
				double gate = 0.12 + 4 * c.bearingUncertainty() + Math.min(1.5, (t.own ? slack(t, tick) : 60) / d)
						+ (t.own ? 0 : Math.min(0.6, 0.04 * (tick - t.lastHeard) / 50.0));
				if (e < gate && e < bestError) {
					best = t;
					bestError = e;
				}
			}
			if (best == null) {
				best = create(c, target, me, tick);
				tracks.add(best);
			}
			best.matched = true;
			if (tick - best.lastHeard >= 10 || best.born == tick) {
				best.plane.bearing(me.x(), me.y(), c.bearing(), Math.max(0.01, 2 * c.bearingUncertainty()));
				best.plane.limitSpeed(24);
				best.lastHeard = tick;
			}
		}
	}

	private Track create(SonarContact c, TargetTracker target, Vec3 me, long tick) {
		Track t = new Track(false, tick);
		double s = Math.sin(c.bearing()), k = Math.cos(c.bearing());
		double range = 1500, sigma = 700;
		if (target.valid() && Math.abs(Geo.turn(c.bearing(), Geo.bearing(me.x(), me.y(), target.plane.x, target.plane.y))) < 0.5) {
			range = Math.max(150, target.distance(me) - 40);
			sigma = Math.min(1200, target.sigma() + 40);
		}
		t.plane.initPolar(me.x() + range * s, me.y() + range * k, -20 * s, -20 * k, c.bearing(), sigma,
				Math.max(20, range * 0.05), 6);
		t.depth.init(target.valid() ? target.z() : me.z(), 0, 60, 2);
		enlist(t, tick);
		return t;
	}

	private record Echo(long tick, double slope, double x, double y, double z, boolean sure, double bearing, double range, double flat, double sr, double sc) {
	}

	/** Matches the echoes of one ping to tracks, best pairs first, never two echoes to one track. */
	private void associateActive(SubmarineInput in, TargetTracker target, Vec3 me, long tick) {
		var echoes = new ArrayList<Echo>();
		for (SonarContact c : in.activeSonarReturns()) {
			if (c.classification() == SonarContact.Classification.SUBMARINE || !(c.range() > 0) || target.claimed(c))
				continue;
			double z = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() : me.z();
			double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(z - me.z())));
			echoes.add(new Echo(tick, (z - me.z()) / Math.max(40, flat), me.x() + flat * Math.sin(c.bearing()), me.y() + flat * Math.cos(c.bearing()), z,
					c.classification() == SonarContact.Classification.TORPEDO, c.bearing(), c.range(), flat, Math.max(1, 0.022 * c.range()), Math.max(1, flat * 0.007)));
		}
		var free = new ArrayList<>(tracks);
		while (!echoes.isEmpty()) {
			Track best = null;
			Echo echo = null;
			double bestScore = 80;
			for (Echo e : echoes) {
				for (Track t : free) {
					double wide = t.own ? slack(t, tick) / 5 : 0;
					double m = t.plane.mahalanobis2(e.x, e.y, e.bearing, e.sr + 10 + wide, e.sc + 8 + wide);
					if (m < bestScore) {
						bestScore = m;
						best = t;
						echo = e;
					}
				}
			}
			if (best == null)
				break;
			free.remove(best);
			echoes.remove(echo);
			absorb(best, echo, tick);
		}
		for (Echo e : echoes) {
			if (!e.sure || nearOwn(e.x, e.y, tick))
				continue;
			// Our own noise can mask a distant torpedo from passive sonar; an echo is proof enough.
			var t = new Track(false, tick);
			double b = Math.atan2(me.x() - e.x, me.y() - e.y);
			t.plane.initPolar(e.x, e.y, 21 * Math.sin(b), 21 * Math.cos(b), e.bearing, e.sr, e.sc, 6);
			t.depth.init(e.z, 0, 5, 2);
			tracks.add(t);
			enlist(t, tick);
			absorb(t, e, tick);
		}
	}

	private static void absorb(Track t, Echo e, long tick) {
		t.plane.fix(e.x, e.y, e.bearing, e.sr, e.sc);
		t.plane.limitSpeed(24.5);
		t.depth.update(e.z, Math.max(0.6, 0.021 * e.range));
		t.depth.rate = Geo.clamp(t.depth.rate, -12, 12);
		t.lastPing = t.lastHeard = tick;
		t.pings++;
		t.echoes.add(e);
		t.missed = 0;
	}

	private boolean nearOwn(double x, double y, long tick) {
		for (Track t : tracks) {
			if (t.own && Math.hypot(t.plane.x - x, t.plane.y - y) < slack(t, tick))
				return true;
		}
		return false;
	}

	private void removeNearest(double x, double y, boolean own) {
		Track best = null;
		double bestD = 900;
		for (Track t : tracks) {
			double d = Math.hypot(t.plane.x - x, t.plane.y - y) + (t.own == own ? 0 : 400);
			if (d < bestD) {
				bestD = d;
				best = t;
			}
		}
		if (best != null)
			tracks.remove(best);
	}
}

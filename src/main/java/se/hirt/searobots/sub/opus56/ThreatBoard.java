package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.CurrentField;
import se.hirt.searobots.api.ExplosionEvent;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.Vec2;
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
	/** Seconds a torpedo out of fuel may need to hit the ground. */
	private static double SINKING = 110;
	/** What a torpedo makes in a long chase, small corrections included. */
	private static final double CRUISE = 22.9;
	/** Average over its first minute, when it still turns and dives a lot. */
	static final double FRESH = 22.2;

	private static final int HABITS = 6;
	private static final double HABIT_STEP = 0.5;
	private static final double PRIOR = 0.8;
	private static final double MEMORY = 6;

	/**
	 * How far ahead of a moving target a torpedo aims, as a multiple of the true lead angle. Zero keeps
	 * its nose on the target and curves in behind, one is a straight collision course, and those that
	 * misjudge the time to impact aim further ahead still.
	 */
	record Habit(double share, double sigma, Line line, Drive drive) {
	}

	/** What moves a torpedo along: its own speed through the water, and the current it runs in. */
	record Drive(double speed, CurrentField currents) {

		/** Speed over ground on a given track. */
		double over(double course, double z) {
			if (currents == null)
				return speed;
			Vec2 c = currents.currentAt(z);
			double sin = Math.sin(course), cos = Math.cos(course), across = c.x() * cos - c.y() * sin;
			return c.x() * sin + c.y() * cos + Math.sqrt(Math.max(1, speed * speed - across * across));
		}

		/** Metres made through the water between two echoes. */
		double through(Echo a, Echo b, double time) {
			if (currents == null)
				return Geo.dist(b.x - a.x, b.y - a.y);
			Vec2 c = currents.currentAt(0.5 * (a.z + b.z));
			return Geo.dist(b.x - a.x - c.x() * time, b.y - a.y - c.y() * time);
		}
	}

	/** Position and velocity of something running straight. */
	record Line(double x, double y, double z, double vx, double vy, double vz, double sigma) {

		/**
		 * The same torpedo's line as it will be after {@code time} seconds, extrapolated back to now.
		 *
		 * @param drive
		 *            what moves it
		 * @param share
		 *            how far ahead of its target it aims, see {@link Habit}
		 */
		Line bend(Drive drive, double mx, double my, double mvx, double mvy, double time, double share) {
			double px = x, py = y, wx = vx, wy = vy, dt = 0.25;
			for (double t = 0; t < time; t += dt) {
				double cx = mx + mvx * t, cy = my + mvy * t;
				if (Math.hypot(cx - px, cy - py) < 60)
					break;
				double course = aim(px, py, cx, cy, mvx, mvy, share), speed = drive.over(course, z + vz * t);
				wx = speed * Math.sin(course);
				wy = speed * Math.cos(course);
				px += wx * dt;
				py += wy * dt;
			}
			return new Line(px - wx * time, py - wy * time, z, wx, wy, vz, sigma);
		}

		/** Distance between where two lines end up. */
		double apart(Line o, double time) {
			return Geo.dist(x + vx * time - o.x - o.vx * time, y + vy * time - o.y - o.vy * time);
		}

		static double aim(double x, double y, double mx, double my, double mvx, double mvy, double share) {
			double sight = Math.atan2(mx - x, my - y);
			return sight + share * Geo.turn(sight, lead(x, y, mx, my, mvx, mvy));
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
		private boolean matched, counted;
		/** Out of fuel. It goes on answering pings until it has sunk, and must not pass for a new one. */
		boolean spent;
		/** Every echo so far, for fitting a straight line. */
		private final List<Echo> echoes = new ArrayList<>();
		/** For one of our interceptors: the torpedo it was sent to meet. */
		Track prey;
		/** When we last sent an interceptor at this one, and when it should get there. */
		long screenedUntil = -1;
		/** Most certain estimate of how far ahead it aims, and how certain. */
		private double share = 1, shareSigma = PRIOR;
		/** Interceptors sent to meet it head-on so far. */
		int met;
		/** Course and speed of one of our own, as we expect its guidance to steer it. */
		private double course, speed;

		Track(boolean own, long born) {
			this.own = own;
			this.born = born;
			this.lastHeard = born;
		}

		/** Seconds it had probably been running when we first noticed it. */
		private double headStart;

		double fuelLeft(long tick) {
			return FUEL_SECONDS - headStart - (tick - born) / 50.0;
		}

		/** How well a way of steering explains the echoes: where that puts it now, and by how much it misses them. */
		private record Fit(double x, double y, double cost, double misfit, double sigma) {
		}

		/** Runs a pursuer with a given habit backwards through its echoes; those older than {@code memory} seconds count less. */
		private Fit fit(Line line, Drive drive, long since, long now, Wake wake, double share, double memory) {
			double sx = line.x, sy = line.y;
			for (int pass = 0;; pass++) {
				double px = sx, py = sy, t = 0;
				double a = 1e-6, b = 0, c = 1e-6, u = 0, w = 0, sum = 0, total = 0;
				for (int i = echoes.size() - 1; i >= 0 && echoes.get(i).tick >= since; i--) {
					Echo e = echoes.get(i);
					double back = (now - e.tick) / 50.0;
					while (t < back - 1e-6) {
						double dt = Math.min(0.5, back - t);
						int w0 = wake.at(now - 50 * t);
						double course = Line.aim(px, py, wake.x[w0], wake.y[w0], wake.vx[w0], wake.vy[w0], share);
						double speed = drive.over(course, e.z);
						px -= speed * Math.sin(course) * dt;
						py -= speed * Math.cos(course) * dt;
						t += dt;
					}
					double dx = e.x - px, dy = e.y - py, sin = Math.sin(e.bearing), cos = Math.cos(e.bearing);
					double fresh = Math.exp(-back / memory), wr = fresh / (e.sr * e.sr), wc = fresh / (e.sc * e.sc);
					double xx = wr * sin * sin + wc * cos * cos, yy = wr * cos * cos + wc * sin * sin;
					double xy = (wr - wc) * sin * cos;
					a += xx;
					b += xy;
					c += yy;
					u += xx * dx + xy * dy;
					w += xy * dx + yy * dy;
					sum += xx * dx * dx + 2 * xy * dx * dy + yy * dy * dy;
					total += fresh;
				}
				double det = a * c - b * b;
				if (pass == 2)
					return new Fit(sx, sy, sum, sum / Math.max(0.5, total), Math.sqrt((a + c) / det));
				sx += (c * u - b * w) / det;
				sy += (a * w - b * u) / det;
			}
		}

		/**
		 * Works out how this torpedo steers by running each possible habit backwards through its echoes.
		 *
		 * @param line
		 *            roughly where it is now
		 * @param drive
		 *            what moves it
		 * @param usual
		 *            the share to expect
		 * @param spread
		 *            how far it may be from that
		 */
		private Habit habit(Line line, Drive drive, long since, long now, Wake wake, double usual, double spread) {
			double[] cost = new double[HABITS];
			Fit fit = null;
			int best = 0;
			for (int k = 0; k < HABITS; k++) {
				// Many only learn to lead as they go, so what it did lately counts most.
				var f = fit(line, drive, since, now, wake, k * HABIT_STEP, MEMORY);
				cost[k] = f.cost + Geo.sq((k * HABIT_STEP - usual) / spread);
				if (k == 0 || cost[k] < cost[best]) {
					fit = f;
					best = k;
				}
			}
			int mid = Math.max(1, Math.min(HABITS - 2, best));
			double bow = cost[mid - 1] - 2 * cost[mid] + cost[mid + 1];
			double off = bow > 1e-6 ? Geo.clamp(0.5 * (cost[mid - 1] - cost[mid + 1]) / bow, -1, 1) : best - mid;
			double share = (mid + off) * HABIT_STEP;
			double unsure = bow > 1e-6 ? Math.min(PRIOR, HABIT_STEP * Math.sqrt(2 / bow)) : PRIOR;
			// Something that does not fit any habit is not after us, or not yet.
			return new Habit(share, unsure, new Line(fit.x, fit.y, line.z, line.vx, line.vy, line.vz,
					fit.sigma * Math.max(1, Math.sqrt(fit.misfit))), drive);
		}

		/** Start for {@link #habit}: the last echo carried on to now. Null when there are too few echoes. */
		Line rough(Drive drive, long since, long now, Vec3 me, double vx, double vy) {
			Echo last = null;
			int n = 0;
			double slope = 0, weight = 0;
			for (Echo e : echoes) {
				if (e.tick >= since) {
					last = e;
					n++;
					slope = 0.8 * slope + e.slope;
					weight = 0.8 * weight + 1;
				}
			}
			if (n < 2)
				return null;
			double course = Line.aim(last.x, last.y, me.x(), me.y(), vx, vy, 1), age = (now - last.tick) / 50.0;
			double speed = drive.over(course, last.z);
			double sin = Math.sin(course), cos = Math.cos(course);
			double x = last.x + speed * age * sin, y = last.y + speed * age * cos;
			// On a collision course the height difference shrinks in step with the range.
			double dx = me.x() - x, dy = me.y() - y;
			double rise = slope / weight * Math.hypot(dx, dy);
			double left = Math.max(3, Kinematics.leadTime(dx, dy, vx, vy));
			return new Line(x, y, me.z() + rise, speed * sin, speed * cos, -rise / left, 50);
		}

		/** Speed through a long chase; most torpedoes keep up with the rest of their kind, some do not. */
		private double cruise(Drive drive, double usual) {
			int n = echoes.size();
			double way = 0, time = 0;
			for (int i = n - 1; i >= 4 && time < 100; i -= 4) {
				Echo a = echoes.get(i - 4), b = echoes.get(i);
				double dt = (b.tick - a.tick) / 50.0;
				way += drive.through(a, b, dt);
				time += dt;
			}
			return time > 45 && way / time < 20.5 ? way / time : usual;
		}

		/** Speed to expect of it in a chase. One of our interceptors may have bent its fins or screw. */
		double pace() {
			if (screenedUntil < 0 || lastPing < screenedUntil + 500)
				return Kinematics.TORPEDO_SPEED;
			// Some also slow down to turn; only believe what has lasted.
			double v = Math.max(recentSpeed(3), recentSpeed(5));
			return v < 19.5 ? Math.max(12, v + 0.8) : Kinematics.TORPEDO_SPEED;
		}

		/** Rough version of {@link #line} from the running track, good enough to see whether a meeting is possible. */
		Line guess(Vec3 me, double vx, double vy) {
			double dx = me.x() - plane.x, dy = me.y() - plane.y, lead = Kinematics.leadTime(dx, dy, vx, vy);
			double b = Math.atan2(dx + vx * lead, dy + vy * lead);
			return new Line(plane.x, plane.y, depth.pos, CRUISE * Math.sin(b), CRUISE * Math.cos(b), 0, 50);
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
	/** Enemy torpedoes whose steering we got a good look at. */
	private final List<Track> studied = new ArrayList<>();
	/** Sum and number of the speeds our echoes gave for their torpedoes, fading over time. Each is off by 2 m/s or so. */
	private double timed, timings;
	private long timedAt;
	/** Seconds after which an echo counts half as much or so, and how many boats hold their torpedoes back. */
	private static final double FADE = 100, SLOWER = 0.4;
	private CurrentField currents;
	private long pingTick = -1;
	private int enemyLaunches;
	/** When we noticed the latest of them. */
	private long lastLaunch;
	/** Those among them that answered two pings, which leaves little doubt. */
	private int confirmed;
	/** Our own position. */
	private Vec3 here;
	private final Wake wake = new Wake();

	/** Where we have been during the last minute and how fast we moved. */
	private static final class Wake {
		private static final int STEP = 10, SIZE = 330;
		private final double[] x = new double[SIZE], y = new double[SIZE], vx = new double[SIZE], vy = new double[SIZE];
		private long first = -1, last = -1;

		void add(long tick, Vec3 me, Vec3 ground) {
			long n = tick / STEP;
			if (n == last)
				return;
			if (first < 0)
				first = n;
			last = n;
			int i = (int) (n % SIZE);
			x[i] = me.x();
			y[i] = me.y();
			vx[i] = ground.x();
			vy[i] = ground.y();
		}

		int at(double tick) {
			long n = Math.max(Math.max(first, last - SIZE + 1), Math.min(last, Math.round(tick / STEP)));
			return (int) (n % SIZE);
		}
	}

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

	/**
	 * Where a torpedo is and how it steers, from its echoes since a given tick and our own movements.
	 * All torpedoes of one boat tend to think alike, so those we have watched before tell what to
	 * expect. Null when there are too few echoes.
	 */
	Habit habit(Track t, long since, long now, Vec3 me, double vx, double vy, double speed) {
		var drive = new Drive(speed, currents);
		var line = t.rough(drive, since, now, me, vx, vy);
		if (line == null)
			return null;
		double weight = 1 / (PRIOR * PRIOR), sum = weight;
		for (Track o : studied) {
			if (o != t) {
				double w = 1 / (o.shareSigma * o.shareSigma + 0.1);
				weight += w;
				sum += w * o.share;
			}
		}
		var h = t.habit(line, drive, since, now, wake, sum / weight, Math.min(PRIOR, Math.sqrt(1 / weight + 0.07)));
		if (h.sigma < Math.min(0.3, t.shareSigma) && h.line.sigma < 25) {
			t.share = h.share;
			t.shareSigma = h.sigma;
			if (!studied.contains(t))
				studied.add(t);
		}
		return h;
	}

	/**
	 * Speed through the water at which a pursuer will go on. Most boats drive their torpedoes flat
	 * out, the others hold back by a metre per second or so, and echoes only tell which after a while.
	 */
	double cruise(Track t) {
		return t.cruise(new Drive(0, currents), timings == 0 ? CRUISE : likely(timed / timings, 4 / timings));
	}

	/** Weighs a measured speed against what we know about torpedoes in general. */
	private static double likely(double v, double blur) {
		double wide = blur + 0.25;
		double flatOut = (1 - SLOWER) * Math.exp(-Geo.sq(v - CRUISE) / (2 * blur)) / Math.sqrt(blur);
		double slower = SLOWER * Math.exp(-Geo.sq(v - CRUISE + 1) / (2 * wide)) / Math.sqrt(wide);
		double other = (v * 0.25 + (CRUISE - 1) * blur) / wide;
		return (flatOut * CRUISE + slower * Math.min(CRUISE, other)) / (flatOut + slower);
	}

	/** Takes note of how the torpedoes around us steer. */
	void study(long now, Vec3 me, double vx, double vy) {
		for (Track t : tracks) {
			if (!t.own && t.lastPing == now && t.screenedUntil < 0 && !t.spent && !t.dead())
				habit(t, Math.max(now - 1500, t.born + 150), now, me, vx, vy, FRESH);
		}
	}

	/** Lowest plausible number of torpedoes the enemy has fired so far. */
	int enemyLaunches() {
		return enemyLaunches;
	}

	long lastLaunch() {
		return lastLaunch;
	}

	int confirmed() {
		return confirmed;
	}

	List<Track> enemy() {
		var out = new ArrayList<Track>();
		for (Track t : tracks) {
			// Hardly confirmed yet practically inside our hull: there is no dodging that, nor is it likely real.
			if (!t.own && !t.spent && !t.dead() && (t.pings > 2 || here == null || t.distance(here) > 60))
				out.add(t);
		}
		return out;
	}

	/** Our torpedoes on their way to the enemy submarine. */
	int ownRunning() {
		int n = 0;
		for (Track t : tracks) {
			if (t.own && t.prey == null && !t.spent)
				n++;
		}
		return n;
	}

	void update(SubmarineInput in, TargetTracker target) {
		long tick = in.tick();
		double dt = in.deltaTimeSeconds();
		var self = in.self();
		Vec3 me = self.pose().position();
		here = me;
		currents = in.environment().currentField();
		wake.add(tick, me, in.groundVelocity());
		for (Track t : tracks) {
			t.matched = false;
			t.spent = t.fuelLeft(tick) < -15;
			if (t.fuelLeft(tick) < 0) {
				double drag = 1 - 0.0075 * Math.hypot(t.plane.vx, t.plane.vy) * dt;
				t.plane.vx *= drag;
				t.plane.vy *= drag;
			} else if (t.own) {
				steerOwn(t, target, tick, dt);
			}
			t.plane.predict(dt);
			t.depth.predict(dt);
			t.depth.pos = Geo.clamp(t.depth.pos, -600, 0);
			if (!t.own && t.fuelLeft(tick) > 0 && (t.pings < 2 || tick - t.lastHeard > 350))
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
			if (t.fuelLeft(tick) < -SINKING)
				return true;
			// Next to us nothing can hide from a ping. Most likely it was one of our own interceptors.
			if (!t.own && t.missed > (t.pings < 3 ? 0 : 1) && t.distance(me) < 150) {
				if (t.pings < 2)
					enemyLaunches--;
				else
					ghosts.add(t);
				return true;
			}
			// Silence far away proves nothing: a ridge may be hiding it.
			boolean lost = !t.own && tick - t.lastHeard > 1000 && t.missed > 5 && t.distance(me) < 700;
			if (lost)
				ghosts.add(t);
			return lost;
		});
		ghosts.removeIf(t -> t.fuelLeft(tick) < -SINKING);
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
			t.headStart = old.headStart;
			t.counted = old.counted;
		} else {
			enemyLaunches++;
			lastLaunch = tick;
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
		// Interceptors drop back at a pace that depends on what they are waiting for.
		return (t.prey != null ? 150 : 70) + 7 * Math.min(60, (tick - t.lastHeard) / 50.0);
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

	private record Echo(long tick, double slope, double x, double y, double z, boolean sure, double bearing, double range, double flat, double sr, double sc, double water) {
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
					c.classification() == SonarContact.Classification.TORPEDO, c.bearing(), c.range(), flat, Math.max(1, 0.022 * c.range()), Math.max(1, flat * 0.007), c.estimatedSpeed()));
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
			// Rather too little than too much: the shooter has moved since, and so may our idea of it.
			if (target.ranged() && target.sigma() < 200)
				t.headStart = Math.min(40, Math.max(0, Geo.dist(e.x - target.plane.x, e.y - target.plane.y) - 100) / 30);
			tracks.add(t);
			enlist(t, tick);
			absorb(t, e, tick);
		}
	}

	private void absorb(Track t, Echo e, long tick) {
		t.plane.fix(e.x, e.y, e.bearing, e.sr, e.sc);
		t.plane.limitSpeed(24.5);
		t.depth.update(e.z, Math.max(0.6, 0.021 * e.range));
		t.depth.rate = Geo.clamp(t.depth.rate, -12, 12);
		t.lastPing = t.lastHeard = tick;
		if (++t.pings == 2 && !t.own && !t.counted) {
			t.counted = true;
			confirmed++;
		}
		t.echoes.add(e);
		t.missed = 0;
		if (!t.own && e.sure && e.water > 0 && t.screenedUntil < 0 && t.fuelLeft(tick) > 0 && tick > t.born + 1500) {
			double keep = Math.exp((timedAt - tick) / 50.0 / FADE);
			timedAt = tick;
			timed = keep * timed + e.water;
			timings = keep * timings + 1;
		}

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

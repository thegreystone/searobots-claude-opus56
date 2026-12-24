package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.ExplosionEvent;
import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Tracks every torpedo in the water, ours and theirs. Sonar does not say who fired a torpedo, so a
 * new contact is ours only if it shows up dead ahead just when one of our own tubes has cleared.
 */
final class ThreatBoard {

	static final double FUEL_SECONDS = 240;

	static final class Track {
		final boolean own;
		final PlanarFilter plane = new PlanarFilter(3.0);
		final AxisFilter depth = new AxisFilter(1.0);
		final long born;
		long lastHeard;
		long lastPing = -1;
		int pings;
		private boolean matched;

		Track(boolean own, long born) {
			this.own = own;
			this.born = born;
			this.lastHeard = born;
		}

		double fuelLeft(long tick) {
			return FUEL_SECONDS - (tick - born) / 50.0;
		}

		double distance(Vec3 p) {
			return Math.hypot(Math.hypot(plane.x - p.x(), plane.y - p.y()), depth.pos - p.z());
		}
	}

	final List<Track> tracks = new ArrayList<>();
	private final List<Long> pendingOwn = new ArrayList<>();
	private int enemyLaunches;

	/** Tell the board that we ordered a launch this tick. */
	void ownLaunch(long tick) {
		pendingOwn.add(tick);
	}

	int enemyLaunches() {
		return enemyLaunches;
	}

	List<Track> enemy() {
		var out = new ArrayList<Track>();
		for (Track t : tracks) {
			if (!t.own)
				out.add(t);
		}
		return out;
	}

	int ownRunning() {
		int n = pendingOwn.size();
		for (Track t : tracks) {
			if (t.own)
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
			t.plane.predict(dt);
			t.depth.predict(dt);
			t.depth.pos = Geo.clamp(t.depth.pos, -600, 0);
			if (!t.own && t.pings < 2)
				chase(t, me);
		}
		for (ExplosionEvent e : in.explosionEvents())
			removeNearest(me.x() + e.rangeMetres() * Math.sin(e.bearing()),
					me.y() + e.rangeMetres() * Math.cos(e.bearing()), e.ownTorpedo());
		associatePassive(in, target, me, tick);
		associateActive(in, me, tick);
		pendingOwn.removeIf(t -> tick - t > 400);
		tracks.removeIf(t -> tick - t.lastHeard > (t.own ? 500 : 750) || t.fuelLeft(tick) < -25);
	}

	/** Until pinged, assume an enemy torpedo runs straight at us at full speed. */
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
				double gate = 0.12 + 4 * c.bearingUncertainty() + Math.min(1.5, 60 / d)
						+ Math.min(0.6, 0.04 * (tick - t.lastHeard) / 50.0);
				if (e < gate && e < bestError) {
					best = t;
					bestError = e;
				}
			}
			if (best == null) {
				best = create(c, self.pose().heading(), target, me, tick);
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

	private Track create(SonarContact c, double heading, TargetTracker target, Vec3 me, long tick) {
		boolean own = false;
		for (int i = 0; i < pendingOwn.size(); i++) {
			long age = tick - pendingOwn.get(i);
			if (age >= 120 && age <= 260 && Math.abs(Geo.turn(heading, c.bearing())) < 0.6) {
				own = true;
				pendingOwn.remove(i);
				break;
			}
		}
		Track t = new Track(own, tick);
		double s = Math.sin(c.bearing()), k = Math.cos(c.bearing());
		if (own) {
			t.plane.initPolar(me.x() + 45 * s, me.y() + 45 * k, 18 * s, 18 * k, c.bearing(), 15, 5, 8);
			t.depth.init(me.z(), 0, 5, 2);
			return t;
		}
		enemyLaunches++;
		double range = 1500, sigma = 700;
		if (target.valid() && Math.abs(Geo.turn(c.bearing(), Geo.bearing(me.x(), me.y(), target.plane.x, target.plane.y))) < 0.5) {
			range = Math.max(150, target.distance(me) - 40);
			sigma = Math.min(1200, target.sigma() + 40);
		}
		t.plane.initPolar(me.x() + range * s, me.y() + range * k, -20 * s, -20 * k, c.bearing(), sigma,
				Math.max(20, range * 0.05), 6);
		t.depth.init(target.valid() ? target.z() : me.z(), 0, 60, 2);
		return t;
	}

	private void associateActive(SubmarineInput in, Vec3 me, long tick) {
		for (SonarContact c : in.activeSonarReturns()) {
			if (c.classification() != SonarContact.Classification.TORPEDO || !(c.range() > 0))
				continue;
			double z = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() : me.z();
			double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(z - me.z())));
			double x = me.x() + flat * Math.sin(c.bearing()), y = me.y() + flat * Math.cos(c.bearing());
			double sr = Math.max(1, 0.022 * c.range()), sc = Math.max(1, flat * 0.007);
			Track best = null;
			double bestScore = 80;
			for (Track t : tracks) {
				double m = t.plane.mahalanobis2(x, y, c.bearing(), sr + 10, sc + 8);
				if (m < bestScore) {
					bestScore = m;
					best = t;
				}
			}
			if (best == null) {
				if (nearOwn(x, y) || flat < 180 && !pendingOwn.isEmpty())
					continue;
				// Our own noise can mask a distant torpedo from passive sonar; an echo is proof enough.
				best = new Track(false, tick);
				double b = Math.atan2(me.x() - x, me.y() - y);
				best.plane.initPolar(x, y, 21 * Math.sin(b), 21 * Math.cos(b), c.bearing(), sr, sc, 6);
				best.depth.init(z, 0, 5, 2);
				tracks.add(best);
				enemyLaunches++;
			}
			best.plane.fix(x, y, c.bearing(), sr, sc);
			best.plane.limitSpeed(24.5);
			best.depth.update(z, Math.max(0.6, 0.021 * c.range()));
			best.depth.rate = Geo.clamp(best.depth.rate, -12, 12);
			best.lastPing = best.lastHeard = tick;
			best.pings++;
		}
	}

	private boolean nearOwn(double x, double y) {
		for (Track t : tracks) {
			if (t.own && Math.hypot(t.plane.x - x, t.plane.y - y) < 250)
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

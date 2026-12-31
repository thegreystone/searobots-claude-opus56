package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.Vec2;
import se.hirt.searobots.api.Vec3;

/** Best estimate of where the enemy submarine is, fused from pings, bearings and engine TMA. */
final class TargetTracker {

	private static final double MAX_SPEED = 15.5;

	final PlanarFilter plane = new PlanarFilter(0.35);
	final AxisFilter depth = new AxisFilter(0.02);
	private boolean valid;
	private boolean ranged;
	private long lastHeard = Long.MIN_VALUE / 2;
	private long lastMachinery = Long.MIN_VALUE / 2;
	private long lastPing = Long.MIN_VALUE / 2;
	private long lastBearingUpdate = Long.MIN_VALUE / 2;
	private double lastBearing = Double.NaN;
	private double lastExcess;
	private SonarContact claimed;
	/** Where it has been lying since when, as far as echoes can tell. */
	private double anchorX, anchorY;
	private int anchorEchoes;
	private long anchorTick;

	void update(SubmarineInput in) {
		long tick = in.tick();
		double dt = in.deltaTimeSeconds();
		Vec3 me = in.self().pose().position();
		if (valid) {
			plane.predict(dt);
			depth.predict(dt);
			depth.rate *= 1 - 0.05 * dt;
			depth.pos = Geo.clamp(depth.pos, -520, -5);
		}
		claimed = null;
		for (SonarContact c : in.activeSonarReturns()) {
			if (c.classification() == SonarContact.Classification.SUBMARINE && c.range() > 0 && plausible(c, me, tick))
				claimed = c;
		}
		// A faint echo may be a torpedo; take it for the submarine only where we expect one.
		for (SonarContact c : in.activeSonarReturns()) {
			if (claimed == null && c.classification() == SonarContact.Classification.UNKNOWN && c.range() > 0
					&& plausible(c, me, tick))
				claimed = c;
		}
		if (claimed != null)
			absorbEcho(claimed, me, tick);
		for (SonarContact c : in.sonarContacts()) {
			if (c.classification() == SonarContact.Classification.TORPEDO)
				continue;
			// Faint unknowns only count when they line up with what we already track.
			if (c.classification() == SonarContact.Classification.UNKNOWN && valid
					&& Math.abs(Geo.turn(Geo.bearing(me.x(), me.y(), plane.x, plane.y), c.bearing())) > 0.5)
				continue;
			absorbBearing(c, me, tick, in);
		}
	}

	/** Could the target have got from where we last placed it to this echo? */
	private boolean plausible(SonarContact c, Vec3 me, long tick) {
		double since = secondsSincePing(tick);
		if (!valid || !ranged || since > 90 && c.classification() == SonarContact.Classification.SUBMARINE)
			return true;
		double x = me.x() + c.range() * Math.sin(c.bearing()), y = me.y() + c.range() * Math.cos(c.bearing());
		double off = Math.hypot(x - plane.x, y - plane.y);
		return off < 150 + 0.06 * c.range() + 14 * Math.min(since, 60);
	}

	/** True if this tick's echo was taken to be the submarine. */
	boolean claimed(SonarContact c) {
		return c == claimed;
	}

	private void absorbEcho(SonarContact c, Vec3 me, long tick) {
		double z = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() : me.z();
		double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(z - me.z())));
		double x = me.x() + flat * Math.sin(c.bearing()), y = me.y() + flat * Math.cos(c.bearing());
		double sr = Math.max(2, 0.022 * c.range());
		double sc = Math.max(1, flat * Math.max(0.0055, c.bearingUncertainty()));
		double sz = Math.max(5, 0.05 * c.range());
		if (!valid || !ranged || plane.mahalanobis2(x, y, c.bearing(), sr, sc) > 40) {
			double vx = 0, vy = 0;
			plane.initPolar(x, y, vx, vy, c.bearing(), sr, sc, 6);
			depth.init(z, 0, sz, 1);
		} else {
			plane.fix(x, y, c.bearing(), sr, sc);
			depth.update(z, sz);
			depth.rate = Geo.clamp(depth.rate, -4, 4);
		}
		plane.limitSpeed(MAX_SPEED);
		if (anchorEchoes == 0 || Math.hypot(x - anchorX, y - anchorY) > 45 + 0.025 * c.range()) {
			anchorX = x;
			anchorY = y;
			anchorTick = tick;
			anchorEchoes = 1;
		} else {
			anchorEchoes++;
			anchorX += (x - anchorX) / Math.min(anchorEchoes, 12);
			anchorY += (y - anchorY) / Math.min(anchorEchoes, 12);
		}
		valid = true;
		ranged = true;
		lastPing = lastHeard = tick;
		lastBearing = c.bearing();
	}

	private void absorbBearing(SonarContact c, Vec3 me, long tick, SubmarineInput in) {
		lastHeard = lastMachinery = tick;
		lastBearing = c.bearing();
		lastExcess = c.signalExcess();
		if (!valid) {
			double r = c.range() > 0 ? Geo.clamp(c.range(), 1200, 6000) : 3500;
			plane.initPolar(me.x() + r * Math.sin(c.bearing()), me.y() + r * Math.cos(c.bearing()), 0, 0, c.bearing(),
					2000, r * Math.max(0.02, c.bearingUncertainty() * 2), 7);
			depth.init(-200, 0, 80, 1);
			valid = true;
			ranged = false;
		}
		if (tick - lastBearingUpdate < 50)
			return;
		lastBearingUpdate = tick;
		// Bearing and range errors wander slowly, so successive readings are far from independent.
		plane.bearing(me.x(), me.y(), c.bearing(), Math.max(0.008, c.bearingUncertainty() * 2.5));
		if (c.range() > 0 && c.rangeUncertainty() < 1e6) {
			double sigma = Math.max(c.rangeUncertainty(), 0.05 * c.range());
			if (sigma < 0.5 * c.range() || !ranged)
				plane.range(me.x(), me.y(), c.range(), Math.max(60, 3.5 * sigma));
			if (!ranged && sigma < 0.3 * c.range() && c.solutionQuality() > 0.5)
				ranged = true;
		}
		Vec2 cur = in.environment().currentField().currentAt(depth.pos);
		if (c.estimatedSpeed() >= 0 && c.signalExcess() > 10) {
			double frac = 0.5 * (1 - 0.9 * Geo.clamp((c.signalExcess() - 5) / 25, 0, 1));
			plane.speed(c.estimatedSpeed(), 0.8 + 3 * frac * Math.max(1, c.estimatedSpeed()), cur.x(), cur.y());
		}
		if (Double.isFinite(c.estimatedHeading()) && c.estimatedSpeed() > 2 && c.solutionQuality() > 0.55) {
			double sigma = Math.toRadians(50) * (1 - c.solutionQuality()) + 0.1;
			plane.course(c.estimatedHeading(), c.estimatedSpeed(), 1.5 + 3 * sigma * c.estimatedSpeed());
		}
		plane.limitSpeed(MAX_SPEED);
	}

	boolean valid() {
		return valid;
	}

	/** True once we have had a genuine range (a ping or a converged passive solution). */
	boolean ranged() {
		return valid && ranged;
	}

	double sigma() {
		return valid ? plane.positionSigma() : 1e9;
	}

	double secondsSinceHeard(long tick) {
		return (tick - lastHeard) / 50.0;
	}

	/** Time since we last heard the target itself, as opposed to an echo off its hull. */
	double secondsSinceMachinery(long tick) {
		return (tick - lastMachinery) / 50.0;
	}

	double secondsSincePing(long tick) {
		return (tick - lastPing) / 50.0;
	}

	/** Seconds over which its echoes have not moved: aground, or lying in wait. */
	double secondsStill() {
		return anchorEchoes < 5 ? 0 : (lastPing - anchorTick) / 50.0;
	}

	double lastBearing() {
		return lastBearing;
	}

	double lastExcess() {
		return lastExcess;
	}

	double distance(Vec3 me) {
		return Math.hypot(plane.x - me.x(), plane.y - me.y());
	}

	double z() {
		return depth.pos;
	}

	void forget() {
		valid = ranged = false;
	}
}

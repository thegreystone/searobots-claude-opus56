package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

/**
 * Deliberately conventional homing torpedo used as a sparring weapon: alpha-beta velocity estimate,
 * lead or pure pursuit, proportional steering, slows down to come around after a miss.
 */
final class RivalTorpedo implements TorpedoController {
	private final boolean lead;
	private final boolean slowTurns;
	private double x, y, z, vx, vy;
	private long last = -1;
	private int fixes;
	private double ox, oy;
	private long t0 = -1;

	RivalTorpedo(boolean lead, boolean slowTurns) {
		this.lead = lead;
		this.slowTurns = slowTurns;
	}

	@Override
	public void onLaunch(TorpedoLaunchContext c) {
		var m = Mission.decode(c.missionData());
		x = m.x();
		y = m.y();
		z = m.z();
		vx = m.vx();
		vy = m.vy();
		ox = m.ownX();
		oy = m.ownY();
	}

	@Override
	public void onTick(TorpedoInput in, TorpedoOutput out) {
		var p = in.self().position();
		if (t0 < 0)
			t0 = in.tick();
		out.activeSonarPing();
		x += vx * 0.02;
		y += vy * 0.02;
		SonarContact best = null;
		double bd = 1e9;
		for (var c : in.activeSonarReturns()) {
			double cx = p.x() + c.range() * Math.sin(c.bearing()), cy = p.y() + c.range() * Math.cos(c.bearing());
			if (Math.hypot(cx - ox, cy - oy) < 200 && Math.hypot(x - ox, y - oy) > 400)
				continue;
			double d = Math.hypot(cx - x, cy - y);
			if (d < bd) {
				bd = d;
				best = c;
			}
		}
		if (best != null) {
			double flat = Math.sqrt(Math.max(1, best.range() * best.range() - Geo.sq(best.estimatedDepth() - p.z())));
			double cx = p.x() + flat * Math.sin(best.bearing()), cy = p.y() + flat * Math.cos(best.bearing());
			double dt = last < 0 ? 1 : (in.tick() - last) / 50.0;
			double a = fixes < 2 ? 1 : 0.6, b = fixes < 2 ? 0 : 0.12;
			vx += b * (cx - x) / dt;
			vy += b * (cy - y) / dt;
			x += a * (cx - x);
			y += a * (cy - y);
			z += 0.6 * (best.estimatedDepth() - z);
			last = in.tick();
			fixes++;
		}
		double d = Math.hypot(x - p.x(), y - p.y());
		double t = lead ? Math.min(30, d / 23) : 0;
		double h = Geo.bearing(p.x(), p.y(), x + vx * t, y + vy * t);
		double e = Geo.turn(in.self().heading(), h);
		out.setRudder(Geo.clamp(e * 2.0 - in.velocity().angular().z() * 6, -0.66, 0.66));
		double wantPitch = Geo.clamp(Math.atan2(z - p.z(), Math.max(40, d)), -0.6, 0.6);
		out.setSternPlanes(Geo.clamp((wantPitch - in.self().pitch()) * 3 - in.velocity().angular().y() * 5, -0.66, 0.66));
		boolean slow = slowTurns && in.tick() - t0 > 400 && Math.abs(e) > 1.0;
		out.setThrottle(slow ? 0.12 : 1);
	}
}

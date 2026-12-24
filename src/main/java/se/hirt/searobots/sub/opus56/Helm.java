package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SubmarineOutput;
import se.hirt.searobots.api.SubmarineState;
import se.hirt.searobots.api.VehicleConfig;

/**
 * Model-based helmsman. The hull answers rudder and planes with a lag of about half a minute, so
 * simple proportional steering swings far past the wanted course. This controller plans a turn rate
 * that can still be stopped in time and inverts the hull's steady-state response to find the
 * deflection that produces it. Control surfaces stall beyond 25 degrees, so full deflection is
 * never commanded.
 */
final class Helm {

	private static final double RHO = 1025.0;
	private static final double TRAVEL = Math.PI / 4;
	private static final double LAG = 30.0;
	private static final double G = 9.81;

	static final VehicleConfig HULL = VehicleConfig.submarine();
	static final double MAX_DEFLECTION = HULL.stallAngle() / TRAVEL;

	private Helm() {
	}

	private static double controlFactor(int hp) {
		double r = hp / 1000.0;
		return 0.4 + 0.6 * r * r;
	}

	static double topSpeed(int hp) {
		double r = hp / 1000.0;
		return 15.0 * Math.sqrt(0.3 + 0.7 * r * r);
	}

	/** Steady turn rate per unit rudder deflection (rad/s). */
	private static double yawGain(double v, int hp) {
		double inertia = HULL.massSurge() * HULL.rotationalInertia() * (1 + 0.05 * v * v);
		return 0.5 * RHO * v * Math.abs(v) * HULL.rudderArea() * HULL.rudderArm() * 2 * Math.PI * TRAVEL
				* controlFactor(hp) / inertia;
	}

	static double maxTurnRate(double v, int hp) {
		return Math.abs(yawGain(v, hp)) * MAX_DEFLECTION;
	}

	static double rudderFor(double headingError, double yawRate, double v, int hp) {
		double gain = yawGain(v, hp);
		if (Math.abs(gain) < 1e-5)
			return 0;
		double max = Math.abs(gain) * MAX_DEFLECTION;
		double wanted = TorpedoPilot.turnProfile(headingError, max, 0.8 * max / LAG, 5.0);
		return Geo.clamp((yawRate + LAG * (wanted - yawRate) / 4.0) / gain, -MAX_DEFLECTION, MAX_DEFLECTION);
	}

	/** Steepest pitch the planes can hold at this speed. */
	static double maxPitch(double v, int hp) {
		double s = 0.5 * RHO * v * v * HULL.planesArea() * HULL.planesArm() * 2 * Math.PI * HULL.stallAngle()
				* controlFactor(hp) / restoring(v);
		return Math.asin(Geo.clamp(s, 0, 0.6));
	}

	private static double restoring(double v) {
		double lateral = 4 * HULL.hullHalfLength() * HULL.hullHalfBeam();
		return HULL.dryMass() * G + 0.5 * RHO * v * v * lateral * 0.10 * HULL.hullHalfLength() / 3;
	}

	/**
	 * Steers towards a heading and depth.
	 *
	 * @param quiet
	 *            avoid ballast noise unless the depth error is large
	 */
	static void steer(
		SubmarineState self, double heading, double depth, double throttle, boolean clutch, boolean quiet,
		SubmarineOutput out) {
		var pose = self.pose();
		double v = self.surgeSpeed();
		int hp = self.hp();
		double yawRate = self.velocity().angular().z();
		out.setRudder(rudderFor(Geo.turn(pose.heading(), heading), yawRate, v, hp));

		double error = depth - pose.position().z();
		double climb = self.velocity().linear().z();
		double heave = climb - v * Math.sin(pose.pitch());

		// Ballast gives slow vertical motion without speed.
		double ballast = 0.5;
		double ballastBand = quiet ? 12 : 4;
		if (Math.abs(error) > ballastBand || v < 3) {
			ballast = 0.5 + Geo.clamp(error * 0.02 - heave * 0.25, -0.5, 0.5);
		} else {
			ballast = 0.5 - Geo.clamp(heave * 0.3, -0.5, 0.5);
		}
		out.setBallast(Geo.clamp(ballast, 0, 1));

		double speed = Math.max(Math.abs(v), 0.5);
		double limit = maxPitch(speed, hp) * 0.95;
		// Climb rate that still leaves room to level out: pitch takes 20 s to reverse.
		double wantedClimb = Math.copySign(Math.min(Math.abs(error) / 14, Math.sqrt(0.07 * Math.abs(error))), error);
		double wantedPitch = Geo.clamp(Math.asin(Geo.clamp((wantedClimb - heave) / Math.max(speed, 2), -0.7, 0.7)),
				-limit, limit);
		double inertia = HULL.massHeave() * HULL.rotationalInertia() * (1 + 0.05 * v * v);
		double planeMoment = 0.5 * RHO * v * Math.abs(v) * HULL.planesArea() * HULL.planesArm() * 2 * Math.PI * TRAVEL
				* controlFactor(hp);
		double pitchRate = self.velocity().angular().y();
		double maxRate = Math.abs(planeMoment) * MAX_DEFLECTION / inertia;
		double wantedRate = TorpedoPilot.turnProfile(wantedPitch - pose.pitch(), maxRate, 0.7 * maxRate / LAG, 5.0);
		double steady = pitchRate + LAG * (wantedRate - pitchRate) / 4.0;
		double moment = steady * inertia + restoring(v) * Math.sin(pose.pitch());
		double planes = Math.abs(planeMoment) < 1e4 ? 0 : moment / planeMoment;
		out.setSternPlanes(Geo.clamp(planes, -MAX_DEFLECTION, MAX_DEFLECTION));

		out.setThrottle(throttle);
		out.setEngineClutch(clutch);
	}
}

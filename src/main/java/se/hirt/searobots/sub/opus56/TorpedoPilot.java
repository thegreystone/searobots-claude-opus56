package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.Pose;
import se.hirt.searobots.api.TorpedoOutput;
import se.hirt.searobots.api.VehicleConfig;
import se.hirt.searobots.api.Velocity;

/**
 * Model-based autopilot for a torpedo. A torpedo's turn rate follows its fins with a lag of several
 * seconds, so the pilot plans the turn rate that can still be stopped in time and then solves for
 * the fin angle that produces it. Fins stall beyond 30 degrees; the pilot never asks for more.
 */
final class TorpedoPilot {

	private static final double RHO = 1025.0;
	private static final double FIN_TRAVEL = Math.PI / 4;
	private static final double SPEED_DAMPING = 0.4;
	private static final double YAW_LAG = 10.0;

	private final VehicleConfig cfg = VehicleConfig.torpedo();
	private final double maxFin = cfg.stallAngle() / FIN_TRAVEL;

	/** Highest sustainable turn rate at a given speed (rad/s). */
	double maxTurnRate(double v) {
		return gain(v, cfg.rudderArea(), cfg.rudderArm(), 1.0) * 2 * Math.PI * Math.sin(cfg.stallAngle());
	}

	private double gain(double v, double area, double arm, double inertiaFactor) {
		double base = cfg.massSurge() * cfg.rotationalInertia();
		return 0.5 * RHO * v * v * area * arm / (base * inertiaFactor + base * SPEED_DAMPING * v * v);
	}

	/** Turn rate that closes an angle error quickly yet can still be braked before overshooting. */
	static double turnProfile(double error, double maxRate, double brake, double settle) {
		double e = Math.abs(error);
		double knee = brake * settle * settle;
		double r = e < knee ? e / settle : Math.sqrt(2 * brake * (e - knee / 2));
		return Math.copySign(Math.min(r, maxRate), error);
	}

	private double fin(double wantedSteadyRate, double gain) {
		double s = Geo.clamp(wantedSteadyRate / Math.max(1e-6, gain * 2 * Math.PI), -1, 1);
		return Geo.clamp(Math.asin(s) / FIN_TRAVEL, -maxFin, maxFin);
	}

	/**
	 * Steers towards a heading and pitch.
	 *
	 * @param calm
	 *            0 for the tightest response, 1 for slow fins. Fin angle costs speed, so a long chase
	 *            wants calm hands.
	 */
	void steer(
		Pose pose, Velocity velocity, double speed, double heading, double pitch, double calm, TorpedoOutput out) {
		double v = Math.max(2, speed);
		double kYaw = gain(v, cfg.rudderArea(), cfg.rudderArm(), 1.0);
		double maxYaw = kYaw * 2 * Math.PI * Math.sin(cfg.stallAngle());
		double yawRate = velocity.angular().z();
		double wantedYaw = turnProfile(Geo.turn(pose.heading(), heading), maxYaw, 0.75 * maxYaw / YAW_LAG, 1.0 + 5 * calm);
		out.setRudder(fin(yawRate + YAW_LAG * (wantedYaw - yawRate) / (0.6 + 3 * calm), kYaw));

		double kPitch = gain(v, cfg.planesArea(), cfg.planesArm(), 1.5);
		double maxPitch = kPitch * 2 * Math.PI * Math.sin(cfg.stallAngle());
		double inertia = cfg.massSurge() * cfg.rotationalInertia() * (1.5 + SPEED_DAMPING * v * v);
		double pitchLag = Geo.clamp(inertia / (cfg.swayDragCoeff() * v), 1.2, 6.0);
		double pitchRate = velocity.angular().y();
		double wantedPitch = turnProfile(pitch - pose.pitch(), maxPitch, 0.75 * maxPitch / pitchLag, 0.8 + 4 * calm);
		out.setSternPlanes(fin(pitchRate + pitchLag * (wantedPitch - pitchRate) / (0.5 + 2 * calm), kPitch));
	}
}

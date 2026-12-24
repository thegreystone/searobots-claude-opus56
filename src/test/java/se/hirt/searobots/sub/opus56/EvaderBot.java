package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.SubmarineController;
import se.hirt.searobots.api.SubmarineInput;
import se.hirt.searobots.api.SubmarineOutput;

/** Scripted target for the torpedo range. Not part of the submission. */
final class EvaderBot implements SubmarineController {
	enum Mode {
		STRAIGHT, RUN, WEAVE, BEAM, SPIRAL, SLOW, RUNDIVE
	}

	private final Mode mode;
	private double heading = Double.NaN;
	private double depth = Double.NaN;
	private double threat = Double.NaN;
	private long heard = -1;

	EvaderBot(Mode mode) {
		this.mode = mode;
	}

	@Override
	public void onTick(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		if (Double.isNaN(heading)) {
			heading = self.pose().heading();
			depth = self.pose().position().z();
		}
		for (SonarContact c : in.sonarContacts()) {
			if (c.classification() == SonarContact.Classification.TORPEDO) {
				threat = c.bearing();
				if (heard < 0)
					heard = in.tick();
			}
		}
		double t = (in.tick() - heard) / 50.0;
		double throttle = 0.35, h = heading, z = depth;
		if (mode == Mode.SLOW)
			throttle = 0.05;
		if (heard >= 0 && t > 1.0 && mode != Mode.STRAIGHT && mode != Mode.SLOW) {
			throttle = 1;
			switch (mode) {
			case RUN -> h = threat + Math.PI;
			case WEAVE -> h = threat + Math.PI + (((int) (t / 22)) % 2 == 0 ? 0.9 : -0.9);
			case BEAM -> h = threat + Math.PI / 2;
			case SPIRAL -> {
				h = self.pose().heading() + 1.5;
				z = ((int) (t / 30)) % 2 == 0 ? -80 : -350;
			}
			case RUNDIVE -> {
				h = threat + Math.PI;
				z = ((int) (t / 40)) % 2 == 0 ? -360 : -100;
			}
			default -> {
			}
			}
		}
		Helm.steer(self, Geo.wrap(h), z, throttle, true, false, out);
	}
}

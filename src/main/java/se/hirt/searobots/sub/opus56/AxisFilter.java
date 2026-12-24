package se.hirt.searobots.sub.opus56;

/** Position/rate Kalman filter for a single axis (used for depth). */
final class AxisFilter {

	double pos, rate;
	private double p00, p01, p11;
	private double pending;
	private final double psd;

	AxisFilter(double psd) {
		this.psd = psd;
	}

	void init(double pos, double rate, double sigmaPos, double sigmaRate) {
		this.pos = pos;
		this.rate = rate;
		p00 = sigmaPos * sigmaPos;
		p11 = sigmaRate * sigmaRate;
		p01 = 0;
		pending = 0;
	}

	void predict(double dt) {
		pos += rate * dt;
		pending += dt;
	}

	void update(double z, double sigma) {
		double dt = pending;
		pending = 0;
		p00 += 2 * dt * p01 + dt * dt * p11 + psd * dt * dt * dt / 3;
		p01 += dt * p11 + psd * dt * dt / 2;
		p11 += psd * dt;
		double s = p00 + sigma * sigma;
		double k0 = p00 / s, k1 = p01 / s;
		double e = z - pos;
		pos += k0 * e;
		rate += k1 * e;
		p11 -= k1 * p01;
		p01 -= k0 * p01;
		p00 -= k0 * p00;
	}

	double sigma() {
		return Math.sqrt(Math.max(0, p00 + 2 * pending * p01 + pending * pending * p11));
	}
}

package se.hirt.searobots.sub.opus56;

/**
 * Constant-velocity Kalman filter in the horizontal plane. The state is ground position and ground
 * velocity; measurements are oriented position fixes (range/bearing style error ellipses), lines of
 * bearing and speed readings.
 */
final class PlanarFilter {

	double x, y, vx, vy;
	/** Covariance, row-major 4x4 in the order x, y, vx, vy. */
	private final double[] p = new double[16];
	private double pendingDt;
	private final double manoeuvrePsd;

	PlanarFilter(double manoeuvrePsd) {
		this.manoeuvrePsd = manoeuvrePsd;
	}

	void init(double x, double y, double vx, double vy, double posVarX, double posVarY, double posCov, double velVar) {
		this.x = x;
		this.y = y;
		this.vx = vx;
		this.vy = vy;
		java.util.Arrays.fill(p, 0);
		p[0] = posVarX;
		p[5] = posVarY;
		p[1] = p[4] = posCov;
		p[10] = p[15] = velVar;
		pendingDt = 0;
	}

	/** Initialises from a range/bearing style fix taken along {@code bearing}. */
	void initPolar(double x, double y, double vx, double vy, double bearing, double sigmaRange, double sigmaCross,
			double sigmaVel) {
		double s = Math.sin(bearing), c = Math.cos(bearing);
		double r2 = sigmaRange * sigmaRange, c2 = sigmaCross * sigmaCross;
		init(x, y, vx, vy, s * s * r2 + c * c * c2, c * c * r2 + s * s * c2, s * c * (r2 - c2), sigmaVel * sigmaVel);
	}

	/** Moves the state; covariance growth is batched until the next measurement. */
	void predict(double dt) {
		x += vx * dt;
		y += vy * dt;
		pendingDt += dt;
	}

	private void flush() {
		double dt = pendingDt;
		if (dt <= 0)
			return;
		pendingDt = 0;
		// P = F P F' with F = [I dt*I; 0 I]
		for (int col = 0; col < 4; col++) {
			p[col] += dt * p[8 + col];
			p[4 + col] += dt * p[12 + col];
		}
		for (int row = 0; row < 4; row++) {
			p[row * 4] += dt * p[row * 4 + 2];
			p[row * 4 + 1] += dt * p[row * 4 + 3];
		}
		double q = manoeuvrePsd;
		double q11 = q * dt * dt * dt / 3, q12 = q * dt * dt / 2, q22 = q * dt;
		p[0] += q11;
		p[5] += q11;
		p[2] += q12;
		p[8] += q12;
		p[7] += q12;
		p[13] += q12;
		p[10] += q22;
		p[15] += q22;
	}

	/** Scalar update for a measurement with row vector h, residual and variance. */
	private void scalar(double h0, double h1, double h2, double h3, double residual, double variance) {
		double k0 = p[0] * h0 + p[1] * h1 + p[2] * h2 + p[3] * h3;
		double k1 = p[4] * h0 + p[5] * h1 + p[6] * h2 + p[7] * h3;
		double k2 = p[8] * h0 + p[9] * h1 + p[10] * h2 + p[11] * h3;
		double k3 = p[12] * h0 + p[13] * h1 + p[14] * h2 + p[15] * h3;
		double s = h0 * k0 + h1 * k1 + h2 * k2 + h3 * k3 + variance;
		if (!(s > 1e-9))
			return;
		double g = residual / s;
		x += k0 * g;
		y += k1 * g;
		vx += k2 * g;
		vy += k3 * g;
		double[] k = {k0, k1, k2, k3};
		for (int r = 0; r < 4; r++) {
			for (int c = 0; c < 4; c++) {
				p[r * 4 + c] -= k[r] * k[c] / s;
			}
		}
	}

	/** Position fix with independent errors along and across {@code bearing}. */
	void fix(double mx, double my, double bearing, double sigmaAlong, double sigmaAcross) {
		flush();
		double s = Math.sin(bearing), c = Math.cos(bearing);
		scalar(s, c, 0, 0, (mx - x) * s + (my - y) * c, sigmaAlong * sigmaAlong);
		scalar(c, -s, 0, 0, (mx - x) * c - (my - y) * s, sigmaAcross * sigmaAcross);
	}

	/** Line of bearing from an observer. */
	void bearing(double ox, double oy, double bearing, double sigma) {
		flush();
		double r = Math.max(30, Math.hypot(x - ox, y - oy));
		double s = Math.sin(bearing), c = Math.cos(bearing);
		double cross = (x - ox) * c - (y - oy) * s;
		scalar(c, -s, 0, 0, -cross, Geo.sq(sigma * r));
	}

	/** Range from an observer. */
	void range(double ox, double oy, double range, double sigma) {
		flush();
		double dx = x - ox, dy = y - oy;
		double r = Math.max(1, Math.hypot(dx, dy));
		scalar(dx / r, dy / r, 0, 0, range - r, sigma * sigma);
	}

	/** Scalar speed through the water, given the local current. */
	void speed(double speed, double sigma, double cx, double cy) {
		double wx = vx - cx, wy = vy - cy;
		double v = Math.hypot(wx, wy);
		if (v < 1.0)
			return;
		flush();
		scalar(0, 0, wx / v, wy / v, speed - v, sigma * sigma);
	}

	/** Course (ground track) measurement, useful once the target is known to move. */
	void course(double heading, double speed, double sigma) {
		flush();
		scalar(0, 0, 1, 0, Math.sin(heading) * speed - vx, sigma * sigma);
		scalar(0, 0, 0, 1, Math.cos(heading) * speed - vy, sigma * sigma);
	}

	/** Largest one-sigma position error (including growth since the last measurement). */
	double positionSigma() {
		double dt = pendingDt;
		double a = p[0] + 2 * dt * p[2] + dt * dt * p[10] + manoeuvrePsd * dt * dt * dt / 3;
		double b = p[5] + 2 * dt * p[7] + dt * dt * p[15] + manoeuvrePsd * dt * dt * dt / 3;
		return Math.sqrt(Math.max(0, a + b));
	}

	double velocitySigma() {
		return Math.sqrt(Math.max(0, p[10] + p[15] + 2 * manoeuvrePsd * pendingDt));
	}

	/** Squared normalised distance of a candidate fix from the predicted position. */
	double mahalanobis2(double mx, double my, double bearing, double sigmaAlong, double sigmaAcross) {
		flush();
		double s = Math.sin(bearing), c = Math.cos(bearing);
		double r2 = sigmaAlong * sigmaAlong, c2 = sigmaAcross * sigmaAcross;
		double a = p[0] + s * s * r2 + c * c * c2;
		double b = p[1] + s * c * (r2 - c2);
		double d = p[5] + c * c * r2 + s * s * c2;
		double det = a * d - b * b;
		if (!(det > 1e-12))
			return Double.MAX_VALUE;
		double dx = mx - x, dy = my - y;
		return (d * dx * dx - 2 * b * dx * dy + a * dy * dy) / det;
	}

	double speedOverGround() {
		return Math.hypot(vx, vy);
	}

	void limitSpeed(double max) {
		double v = speedOverGround();
		if (v > max) {
			vx *= max / v;
			vy *= max / v;
		}
	}
}

package se.hirt.searobots.sub.opus56;

import java.util.Arrays;

/**
 * Extended Kalman filter for a hull that may be turning. The state is ground position, ground
 * velocity and turn rate (clockwise, rad/s). Submarines change turn rate slowly, so once the filter
 * has seen a few seconds of a circle it can tell where on that circle the target will be next.
 */
final class TurnFilter {

	private static final int N = 5;
	/** Tightest turn a submarine can hold, with a little margin (rad/s). */
	private static final double MAX_TURN = 0.088;
	private static final double SPEED_PSD = 0.12;
	private static final double TURN_PSD = 1.2e-4;

	double x, y, vx, vy, w;
	private final double[] p = new double[N * N];
	private final double[] t = new double[N * N];
	private final double[] f = new double[N * N];
	private double pendingDt;

	void init(double x, double y, double vx, double vy, double varX, double varY, double cov, double velVar) {
		this.x = x;
		this.y = y;
		this.vx = vx;
		this.vy = vy;
		w = 0;
		Arrays.fill(p, 0);
		p[0] = varX;
		p[6] = varY;
		p[1] = p[5] = cov;
		p[12] = p[18] = velVar;
		p[24] = 0.03 * 0.03;
		pendingDt = 0;
	}

	void initPolar(double x, double y, double vx, double vy, double bearing, double sigmaRange, double sigmaCross,
			double sigmaVel) {
		double s = Math.sin(bearing), c = Math.cos(bearing);
		double r2 = sigmaRange * sigmaRange, c2 = sigmaCross * sigmaCross;
		init(x, y, vx, vy, s * s * r2 + c * c * c2, c * c * r2 + s * s * c2, s * c * (r2 - c2), sigmaVel * sigmaVel);
	}

	/** Moves the state along its arc; covariance growth is batched until the next measurement. */
	void predict(double dt) {
		double a = w * dt, c = 1 - a * a / 2, s = a;
		double nx = vx * c + vy * s, ny = vy * c - vx * s;
		x += (vx + nx) / 2 * dt;
		y += (vy + ny) / 2 * dt;
		vx = nx;
		vy = ny;
		pendingDt += dt;
	}

	private void flush() {
		while (pendingDt > 1e-6) {
			double dt = Math.min(1.0, pendingDt);
			pendingDt -= dt;
			step(dt);
		}
		pendingDt = 0;
	}

	private void step(double dt) {
		double a = w * dt, c = Math.cos(a), s = Math.sin(a);
		Arrays.fill(f, 0);
		f[0] = f[6] = f[24] = 1;
		f[2] = dt * (1 + c) / 2;
		f[3] = dt * s / 2;
		f[4] = dt * dt / 2 * vy;
		f[7] = -dt * s / 2;
		f[8] = dt * (1 + c) / 2;
		f[9] = -dt * dt / 2 * vx;
		f[12] = c;
		f[13] = s;
		f[14] = dt * vy;
		f[17] = -s;
		f[18] = c;
		f[19] = -dt * vx;
		multiply(f, p, t, false);
		multiply(t, f, p, true);
		double q = SPEED_PSD;
		double q11 = q * dt * dt * dt / 3, q12 = q * dt * dt / 2;
		p[0] += q11;
		p[6] += q11;
		p[2] += q12;
		p[10] += q12;
		p[8] += q12;
		p[16] += q12;
		p[12] += q * dt;
		p[18] += q * dt;
		p[24] += TURN_PSD * dt;
	}

	private static void multiply(double[] a, double[] b, double[] out, boolean transposeB) {
		for (int r = 0; r < N; r++) {
			for (int c = 0; c < N; c++) {
				double sum = 0;
				for (int k = 0; k < N; k++)
					sum += a[r * N + k] * (transposeB ? b[c * N + k] : b[k * N + c]);
				out[r * N + c] = sum;
			}
		}
	}

	/** Position fix with independent errors along and across {@code bearing}. */
	void fix(double mx, double my, double bearing, double sigmaAlong, double sigmaAcross) {
		flush();
		double s = Math.sin(bearing), c = Math.cos(bearing);
		scalar(s, c, (mx - x) * s + (my - y) * c, sigmaAlong * sigmaAlong);
		scalar(c, -s, (mx - x) * c - (my - y) * s, sigmaAcross * sigmaAcross);
		w = Geo.clamp(w, -MAX_TURN, MAX_TURN);
	}

	private void scalar(double hx, double hy, double residual, double variance) {
		double[] k = new double[N];
		for (int r = 0; r < N; r++)
			k[r] = p[r * N] * hx + p[r * N + 1] * hy;
		double s = hx * k[0] + hy * k[1] + variance;
		if (!(s > 1e-9))
			return;
		double g = residual / s;
		x += k[0] * g;
		y += k[1] * g;
		vx += k[2] * g;
		vy += k[3] * g;
		w += k[4] * g;
		for (int r = 0; r < N; r++) {
			for (int c = 0; c < N; c++)
				p[r * N + c] -= k[r] * k[c] / s;
		}
	}

	double mahalanobis2(double mx, double my, double bearing, double sigmaAlong, double sigmaAcross) {
		flush();
		double s = Math.sin(bearing), c = Math.cos(bearing);
		double r2 = sigmaAlong * sigmaAlong, c2 = sigmaAcross * sigmaAcross;
		double a = p[0] + s * s * r2 + c * c * c2;
		double b = p[1] + s * c * (r2 - c2);
		double d = p[6] + c * c * r2 + s * s * c2;
		double det = a * d - b * b;
		if (!(det > 1e-12))
			return Double.MAX_VALUE;
		double dx = mx - x, dy = my - y;
		return (d * dx * dx - 2 * b * dx * dy + a * dy * dy) / det;
	}

	/**
	 * Displacement after {@code time} seconds, assuming the present turn eases off over
	 * {@code persistence} seconds.
	 */
	double[] ahead(double time, double persistence) {
		double px = 0, py = 0, ux = vx, uy = vy;
		double sure = w * w / (w * w + 0.5 * p[24] + 1e-9);
		double step = Math.max(0.5, time / 40);
		for (double s = 0; s < time; s += step) {
			double dt = Math.min(step, time - s);
			double a = w * sure * Math.exp(-s / persistence) * dt;
			double c = Math.cos(a), q = Math.sin(a);
			double nx = ux * c + uy * q, ny = uy * c - ux * q;
			px += (ux + nx) / 2 * dt;
			py += (uy + ny) / 2 * dt;
			ux = nx;
			uy = ny;
		}
		return new double[] {px, py};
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

package se.hirt.searobots.sub.opus56;

import java.util.Locale;

/**
 * Orders handed from the submarine to a torpedo at launch. Encoded as a readable
 * semicolon-separated string: kind, reference tick, target state, own-ship state, fix quality.
 */
record Mission(Kind kind, long tick, double x, double y, double z, double vx, double vy, double vz, double sigma,
		double ownX, double ownY, double ownZ, double ownVx, double ownVy) {

	enum Kind {
		/** Hunt a submarine. */
		HUNT,
		/** Meet an incoming torpedo at a predicted place and time and blow it up. */
		SCREEN
	}

	String encode() {
		return String.format(Locale.ROOT, "%s;%d;%.1f;%.1f;%.1f;%.2f;%.2f;%.2f;%.1f;%.1f;%.1f;%.1f;%.2f;%.2f", kind,
				tick, x, y, z, vx, vy, vz, sigma, ownX, ownY, ownZ, ownVx, ownVy);
	}

	/** Returns null when the orders are missing or malformed. */
	static Mission decode(String text) {
		if (text == null)
			return null;
		String[] f = text.split(";");
		if (f.length != 14)
			return null;
		try {
			double[] v = new double[12];
			for (int i = 0; i < v.length; i++) {
				v[i] = Double.parseDouble(f[i + 2]);
			}
			return new Mission(Kind.valueOf(f[0]), Long.parseLong(f[1]), v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7],
					v[8], v[9], v[10], v[11]);
		} catch (IllegalArgumentException e) {
			return null;
		}
	}
}

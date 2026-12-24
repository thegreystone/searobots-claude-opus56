package se.hirt.searobots.sub.opus56;

/** Prints the range inside which a bolting target gets caught, by target aspect and speed. */
public final class Zones {
	public static void main(String[] a) {
		double[] speeds = {0, 4, 8, 12, 15};
		double[] aspects = {0, 45, 90, 135, 180};
		for (double off : new double[] {0, 90, 180}) {
			System.out.printf("shooter off-bow %.0f deg; rows target speed, columns aspect 0=heading at shooter .. 180=running%n", off);
			for (double v : speeds) {
				System.out.printf("  v=%4.0f", v);
				for (double as : aspects) {
					double lo = 100, hi = 5000;
					while (hi - lo > 10) {
						double r = (lo + hi) / 2;
						double h = Math.PI + Math.toRadians(as);
						double t = Kinematics.catchTime(0, 0, Math.toRadians(off), 8, 0, r, v * Math.sin(h), v * Math.cos(h), 1.5, 15);
						if (t < 232)
							lo = r;
						else
							hi = r;
					}
					System.out.printf("  %5.0f", lo);
				}
				System.out.println();
			}
		}
	}
}

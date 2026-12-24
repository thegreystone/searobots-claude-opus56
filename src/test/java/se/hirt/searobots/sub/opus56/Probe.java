package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.io.PrintWriter;
import java.util.List;
import java.util.Locale;

/** The real submarine with a window into its own sensors and beliefs. */
public final class Probe implements SubmarineController {
	private final OpusSubmarine inner = new OpusSubmarine();
	private PrintWriter w;
	private int lastTracks;

	@Override
	public String name() {
		return inner.name();
	}

	@Override
	public TorpedoController createTorpedoController() {
		return inner.createTorpedoController();
	}

	@Override
	public void onMatchStart(MatchContext c) {
		try {
			w = new PrintWriter(System.getProperty("probe", "target/probe.txt"));
		} catch (java.io.IOException e) {
			throw new IllegalStateException(e);
		}
		inner.onMatchStart(c);
	}

	@Override
	public void setObjectives(List<StrategicWaypoint> m) {
		inner.setObjectives(m);
	}

	@Override
	public void onTick(SubmarineInput in, SubmarineOutput out) {
		inner.onTick(in, out);
		var p = in.self().pose().position();
		double t = in.tick() / 50.0;
		if (in.tick() % 100 == 0) {
			w.printf(Locale.ROOT, "%7.1f me(%.0f,%.0f,%.0f) h%.0f->%.0f v%.1f/%.1f |", t, p.x(), p.y(), p.z(),
					Math.toDegrees(in.self().pose().heading()), Math.toDegrees(inner.heading), in.self().surgeSpeed(), inner.speed);
			for (var c : in.sonarContacts())
				w.printf(Locale.ROOT, " %s b%.0f se%.0f", c.classification().name().substring(0, 3), Math.toDegrees(c.bearing()), c.signalExcess());
			w.print(" || tgt ");
			if (inner.target.valid())
				w.printf(Locale.ROOT, "(%.0f,%.0f) v(%.1f,%.1f) s%.0f heard%.0f", inner.target.plane.x, inner.target.plane.y,
						inner.target.plane.vx, inner.target.plane.vy, inner.target.sigma(), inner.target.secondsSinceHeard(in.tick()));
			for (var k : inner.threats.tracks)
				w.printf(Locale.ROOT, " %s(%.0f,%.0f v%.0f/%.0f p%d)", k.own ? "own" : "FOE", k.plane.x, k.plane.y, k.plane.vx, k.plane.vy, k.pings);
			w.println();
			w.flush();
		}
		if (in.tick() % 200 == 0 && !inner.threats.enemy().isEmpty() && Boolean.getBoolean("fan")) {
			for (int k = 0; k < 24; k++) {
				var e = Kinematics.rollout(in.self(), k * Geo.TWO_PI / 24, 1, inner.sea, inner.threats.enemy(), in.tick(), 230);
				w.printf(Locale.ROOT, " %d:%s/%s", k * 15, e.hitTime() > 999 ? "-" : (int) e.hitTime(), e.groundTime() > 999 ? "-" : (int) e.groundTime());
			}
			w.println();
		}
		for (var c : in.activeSonarReturns())
			w.printf(Locale.ROOT, "%7.1f ECHO %s r%.0f b%.0f z%.0f%n", t, c.classification(), c.range(), Math.toDegrees(c.bearing()), c.estimatedDepth());
	}
}

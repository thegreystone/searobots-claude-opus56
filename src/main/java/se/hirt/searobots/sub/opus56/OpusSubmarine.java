package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.util.List;

/**
 * Opus 5.6 attack submarine. Pings to know, manoeuvres to stay outside the enemy's reach, and
 * shoots only when a torpedo can run the target down even if it bolts the moment it hears the
 * launch.
 */
public final class OpusSubmarine implements SubmarineController {

	private static final double WORK_DEPTH = -280;
	private static final double SEARCH_SPEED = 8;
	private static final double ATTACK_SPEED = 8.5;
	private static final double MAX_CATCH_TIME = 200;

	private MatchConfig config;
	private Seabed sea;
	private TargetTracker target;
	private ThreatBoard threats;

	private double heading;
	private double speed;
	private double depth;
	private double orderedDepth;
	private String status = "";
	private boolean started;
	private long nextDecision;
	private long lastPing;
	private long lastShot;
	private int salvoLeft;
	private int patrolIndex;
	private double[] leg;
	private long legTick;
	private double goalX, goalY;
	private int hits;
	private long hitTick;
	private List<StrategicWaypoint> objectives = List.of();
	private int objective;

	@Override
	public String name() {
		return "Opus 5.6";
	}

	@Override
	public String shortName() {
		return "O6";
	}

	@Override
	public TorpedoController createTorpedoController() {
		return new OpusTorpedo();
	}

	@Override
	public void onMatchStart(MatchContext context) {
		config = context.config();
		sea = new Seabed(context.terrain(), config.battleArea());
		target = new TargetTracker();
		threats = new ThreatBoard();
		started = false;
		nextDecision = 0;
		lastPing = -10_000;
		lastShot = -10_000;
		salvoLeft = 0;
		patrolIndex = 0;
		leg = null;
		hits = 0;
		hitTick = Long.MIN_VALUE / 2;
		objective = 0;
	}

	@Override
	public void setObjectives(List<StrategicWaypoint> mandatory) {
		objectives = mandatory == null ? List.of() : List.copyOf(mandatory);
		objective = 0;
	}

	@Override
	public void onTick(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		Vec3 me = self.pose().position();
		if (!started) {
			started = true;
			orderedDepth = Double.NaN;
			heading = self.pose().heading();
			depth = me.z();
			speed = SEARCH_SPEED;
		}
		target.update(in);
		threats.update(in, target);
		for (ExplosionEvent e : in.explosionEvents()) {
			if (e.ownTorpedo() && e.submarineHit() && e.rangeMetres() > 60) {
				hits++;
				hitTick = in.tick();
			}
		}

		if (in.tick() >= nextDecision) {
			decide(in, out);
			nextDecision = in.tick() + (threats.enemy().isEmpty() ? 25 : 15);
		}
		fireControl(in, out);

		double v = self.surgeSpeed();
		double power = 0.3 + 0.7 * Geo.sq(self.hp() / 1000.0);
		double throttle = Geo.clamp(Geo.sq(speed / 15) / power + 0.5 * (speed - v), 0, 1);
		if (in.tick() % 10 == 0 || Double.isNaN(orderedDepth))
			orderedDepth = safeDepth(self, depth);
		Helm.steer(self, heading, orderedDepth, throttle, true, false, out);
		out.setStatus(status);
		publish(in, out);
	}

	/**
	 * After a hit the target may be a wreck: silent, yet still echoing our pings. The match ends by
	 * itself once the water is clear, so hold fire until we hear machinery or enough time has gone.
	 */
	private boolean maybeWreck(long tick) {
		double since = (tick - hitTick) / 50.0;
		return since < 45 && !(since > 3 && target.secondsSinceMachinery(tick) < 1);
	}

	/** A torpedo leaves the tube slowly and needs room under it before it can climb. */
	private boolean tubesClear(SubmarineState self) {
		Vec3 p = self.pose().position();
		double h = self.pose().heading();
		for (double s = 40; s <= 260; s += 20) {
			double z = p.z() + Math.min(s, 90) * Math.sin(self.pose().pitch());
			if (sea.terrain.elevationAt(p.x() + s * Math.sin(h), p.y() + s * Math.cos(h)) > z - 14)
				return false;
		}
		return true;
	}

	// ── Decisions ────────────────────────────────────────────────────

	private void decide(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		Vec3 me = self.pose().position();
		long tick = in.tick();
		var incoming = threats.enemy();
		double wantHeading, wantSpeed;
		double distance = target.valid() ? target.distance(me) : Kinematics.NEVER;
		boolean fresh = target.valid() && target.secondsSinceHeard(tick) < 60;

		if (objective < objectives.size()) {
			var o = objectives.get(objective);
			if (Math.hypot(o.x() - me.x(), o.y() - me.y()) < o.arrivalRadius() * 0.8)
				objective++;
		}

		if (objective < objectives.size() && incoming.isEmpty() && !fresh) {
			var o = objectives.get(objective);
			status = "TRANSIT";
			wantHeading = headingTo(me, tick, o.x(), o.y());
			wantSpeed = 9;
		} else if (maybeWreck(tick)) {
			status = "ASSESS";
			wantHeading = target.valid() ? Geo.bearing(target.plane.x, target.plane.y, me.x(), me.y()) : heading;
			wantSpeed = 9;
		} else if (fresh && target.ranged()) {
			double brg = Geo.bearing(me.x(), me.y(), target.plane.x, target.plane.y);
			boolean shotsRunning = threats.ownRunning() > 0;
			if (self.torpedoesRemaining() == 0) {
				status = "WITHDRAW";
				wantHeading = brg + Math.PI;
				wantSpeed = distance < 3500 ? 13 : 8;
			} else if (shotsRunning && distance < 2600) {
				status = "OPEN";
				wantHeading = brg + Math.PI;
				wantSpeed = 14;
			} else if (shotsRunning) {
				status = "SHADOW";
				wantHeading = brg + Math.PI / 2;
				wantSpeed = 8;
			} else {
				status = "CLOSE";
				double t = Geo.clamp(distance / 15, 0, 120);
				wantHeading = headingTo(me, tick, target.plane.x + target.plane.vx * t * 0.5,
						target.plane.y + target.plane.vy * t * 0.5);
				wantSpeed = ATTACK_SPEED;
			}
		} else if (target.valid() && target.secondsSinceHeard(tick) < 400) {
			status = "INVESTIGATE";
			wantHeading = headingTo(me, tick, target.plane.x, target.plane.y);
			wantSpeed = SEARCH_SPEED;
			if (distance < 400 && !fresh)
				target.forget();
		} else {
			status = "SEARCH";
			double[] goal = patrolGoal(me);
			wantHeading = headingTo(me, tick, goal[0], goal[1]);
			wantSpeed = SEARCH_SPEED;
		}
		wantHeading = Geo.wrap(wantHeading);
		chooseCourse(self, wantHeading, wantSpeed, incoming, tick);
		planPing(in, out, incoming, distance);
	}

	/** Picks the course closest to the wanted one that is safe from ground, border and torpedoes. */
	private void chooseCourse(
		SubmarineState self, double want, double wantSpeed, List<ThreatBoard.Track> incoming, long tick) {
		depth = WORK_DEPTH;
		if (!incoming.isEmpty()) {
			escape(self, want, incoming, tick);
			return;
		}
		int steps = 36;
		double bestScore = Double.NEGATIVE_INFINITY, bestHeading = want, bestGround = 0;
		for (int k = 0; k < steps; k++) {
			double offset = (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Geo.TWO_PI / steps;
			double h = Geo.wrap(want + offset);
			var e = Kinematics.rollout(self, h, Geo.sq(wantSpeed / 15), sea, incoming, tick, 90);
			double score = -10 * Math.abs(offset) - 6 * Math.abs(Geo.turn(heading, h));
			if (e.groundTime() < 90)
				score -= 30 + 0.12 * Geo.sq(90 - e.groundTime());
			if (score > bestScore) {
				bestScore = score;
				bestHeading = h;
				bestGround = e.groundTime();
			}
			if (k == 0 && e.groundTime() >= 90)
				break;
		}
		heading = bestHeading;
		// Boxed in: slow down to buy time for the turn.
		speed = bestGround < 80 ? Math.min(wantSpeed, 5.5) : wantSpeed;
	}

	/**
	 * Finds the course that postpones trouble the longest. Running aground at full speed is as fatal
	 * as a torpedo, so both count alike; when the ground is what ends a run, a second leg around it
	 * is tried as well.
	 */
	private void escape(SubmarineState self, double want, List<ThreatBoard.Track> incoming, long tick) {
		int steps = 24;
		double bestScore = Double.NEGATIVE_INFINITY, bestHeading = heading, bestTime = 0;
		for (int k = 0; k < steps; k++) {
			double h = k * Geo.TWO_PI / steps;
			var e = Kinematics.rollout(self, h, 1, sea, incoming, tick, 230);
			double score = escapeScore(e);
			double time = e.survival();
			if (e.groundTime() < e.hitTime()) {
				double at = Math.max(4, e.groundTime() - 32);
				for (double bend : BENDS) {
					var f = Kinematics.rollout(self, h, at, h + bend, 1, sea, incoming, tick, 230);
					double alt = escapeScore(f) - 3;
					if (alt > score) {
						score = alt;
						time = f.survival();
					}
				}
			}
			score -= 4 * Math.abs(Geo.turn(heading, h)) + 3 * Math.abs(Geo.turn(want, h));
			if (score > bestScore) {
				bestScore = score;
				bestHeading = h;
				bestTime = time;
			}
		}
		heading = bestHeading;
		speed = 15;
		status = bestTime < Kinematics.NEVER ? "EVADE " + (int) bestTime : "OUTRUN";
	}

	private static final double[] BENDS = {-1.9, -1.0, 1.0, 1.9};

	private static double escapeScore(Kinematics.Escape e) {
		if (e.survival() >= Kinematics.NEVER)
			return 400 + 0.3 * Math.min(500, e.closest());
		return e.survival();
	}

	private double headingTo(Vec3 me, long tick, double x, double y) {
		double age = (tick - legTick) / 50.0;
		if (leg == null || Math.hypot(x - goalX, y - goalY) > 60 + 8 * age || age > 30
				|| Math.hypot(leg[0] - me.x(), leg[1] - me.y()) < 220) {
			leg = sea.leg(me, x, y);
			legTick = tick;
			goalX = x;
			goalY = y;
		}
		return Geo.bearing(me.x(), me.y(), leg[0], leg[1]);
	}

	private double[] patrolGoal(Vec3 me) {
		for (int guard = 0; guard < 20; guard++) {
			double r = patrolIndex % 3 == 0 ? 800 : 3600;
			double a = patrolIndex * 2.4 + 0.3;
			double x = r * Math.sin(a), y = r * Math.cos(a);
			if (sea.peak(x, y) < -120 && Math.hypot(x - me.x(), y - me.y()) > 350)
				return new double[] {x, y};
			patrolIndex++;
		}
		return new double[] {0, 0};
	}

	// ── Sonar ────────────────────────────────────────────────────────

	private void planPing(SubmarineInput in, SubmarineOutput out, List<ThreatBoard.Track> incoming, double distance) {
		if (in.activeSonarCooldownTicks() > 0)
			return;
		double idle = (in.tick() - lastPing) / 50.0;
		double wait;
		if (!incoming.isEmpty())
			wait = 5;
		else if (!target.valid())
			wait = 20;
		else if (target.secondsSinceHeard(in.tick()) > 15)
			wait = 12;
		else if (distance < 3200)
			wait = 5;
		else
			wait = 15;
		if (idle >= wait) {
			out.activeSonarPing();
			lastPing = in.tick();
		}
	}

	// ── Weapons ──────────────────────────────────────────────────────

	private void fireControl(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		long tick = in.tick();
		if (self.torpedoesRemaining() == 0 || !target.ranged())
			return;
		if (maybeWreck(tick)) {
			salvoLeft = 0;
			return;
		}
		if (!tubesClear(self))
			return;
		if (salvoLeft > 0) {
			if (tick - lastShot >= 225)
				launch(in, out);
			return;
		}
		if (in.activeSonarReturns().isEmpty() || threats.ownRunning() > 0 || tick - lastShot < 500)
			return;
		if (target.secondsSincePing(tick) > 0.5 || target.sigma() > 150)
			return;
		Vec3 me = self.pose().position();
		if (target.distance(me) > 3200 || !lineOpen(me))
			return;
		double t = Kinematics.catchTime(me.x(), me.y(), self.pose().heading(), Math.max(0, self.surgeSpeed()),
				target.plane.x, target.plane.y, target.plane.vx, target.plane.vy, 1.5, 15);
		if (t < MAX_CATCH_TIME) {
			salvoLeft = Math.min(2, self.torpedoesRemaining());
			launch(in, out);
		}
	}

	private boolean lineOpen(Vec3 me) {
		return Geo.ridge(sea.terrain, me.x(), me.y(), target.plane.x, target.plane.y, 20) < -25;
	}

	private void launch(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		var m = new Mission(Mission.Kind.HUNT, in.tick(), target.plane.x, target.plane.y, target.z(), target.plane.vx,
				target.plane.vy, Geo.clamp(target.sigma(), 10, 600), me.x(), me.y(), me.z(), g.x(), g.y());
		out.launchTorpedo(new TorpedoLaunchCommand(Geo.bearing(me.x(), me.y(), target.plane.x, target.plane.y), 0,
				config.minFuseRadius(), m.encode()));
		threats.ownLaunch(in.tick());
		lastShot = in.tick();
		salvoLeft--;
	}

	// ── Depth ────────────────────────────────────────────────────────

	/**
	 * Deepest allowed depth given the ground along our track. Depth changes are slow, so rising
	 * ground more than a kilometre ahead already matters.
	 */
	private double safeDepth(SubmarineState self, double wanted) {
		Vec3 p = self.pose().position();
		double v = Math.max(2, self.surgeSpeed());
		double h = self.pose().heading();
		double rate = self.velocity().angular().z();
		double climb = Math.max(0.8, 0.12 * v);
		double x = p.x(), y = p.y();
		double need = sea.peak(x, y) + Seabed.CLEARANCE;
		double step = 40, dt = step / v;
		double room = target != null && leg != null ? Math.hypot(leg[0] - x, leg[1] - y) + 150 : 1e9;
		for (double s = step; s <= Math.min(room, 1700); s += step) {
			double error = Geo.turn(h, heading);
			rate += (Geo.clamp(error * 0.2, -0.06, 0.06) - rate) * Math.min(1, dt / 12);
			h += rate * dt;
			x += step * Math.sin(h);
			y += step * Math.cos(h);
			need = Math.max(need, sea.peak(x, y) + Seabed.CLEARANCE - climb * Math.max(0, s / v - 8));
		}
		return Geo.clamp(Math.max(wanted, need), -390, -22);
	}

	private void publish(SubmarineInput in, SubmarineOutput out) {
		if (target.valid()) {
			double alive = Geo.clamp(1 - target.secondsSinceHeard(in.tick()) / 300, 0, 1);
			out.publishContactEstimate(new ContactEstimate(target.plane.x, target.plane.y,
					alive * Geo.clamp(1 - target.sigma() / 1000, 0, 1), alive, target.sigma(),
					Geo.wrap(Math.atan2(target.plane.vx, target.plane.vy)), target.plane.speedOverGround(), "enemy"));
		}
	}
}

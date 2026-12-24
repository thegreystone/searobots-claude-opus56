package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.util.List;

/**
 * Opus 5.6 attack submarine. Pings to know, manoeuvres to stay outside the enemy's reach, and
 * shoots only when a torpedo can run the target down even if it bolts the moment it hears the
 * launch.
 */
public final class OpusSubmarine implements SubmarineController {

	static double WORK_DEPTH = -280;
	/** Shallow enough to slip over most ridges. */
	static double ESCAPE_DEPTH = -60;
	private static final double SEARCH_SPEED = 8;
	private static final double ATTACK_SPEED = 8.5;
	/** Spare reach we want before shooting, in metres of tail chase. */
	private static final double SURE_SHOT = 130;
	/** Distance an enemy torpedo should fall short by if fired at us right now. */
	private static final double SAFETY = 220;
	private static final int MAGAZINE = 8;

	private MatchConfig config;
	Seabed sea;
	TargetTracker target;
	ThreatBoard threats;

	double heading;
	double speed;
	private double depth;
	private double orderedDepth;
	private String status = "";
	private boolean started;
	private long nextDecision;
	private long lastPing;
	private long lastShot;
	private int salvoLeft;
	String debug = "";
	/** Test switch: interceptors only. */
	boolean holdFire;
	private double steadyHeading;
	private long steadySince;
	private long holdUntil;
	private double holdHeading;
	private int patrolIndex;
	private double[] leg;
	private long legTick;
	private double goalX, goalY;
	private Plan plan;
	private Plan retreat;
	private boolean trapped;
	private long nextRetreatCheck;
	/** When and where a ping last showed the enemy with no torpedo in the water. */
	private long cleanTick;
	private double cleanX, cleanY;
	private long nextExplore;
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
		steadyHeading = 0;
		steadySince = 0;
		holdUntil = 0;
		patrolIndex = 0;
		leg = null;
		hits = 0;
		hitTick = Long.MIN_VALUE / 2;
		objective = 0;
		plan = null;
		retreat = null;
		trapped = false;
		nextExplore = 0;
		nextRetreatCheck = 0;
		cleanTick = Long.MIN_VALUE / 2;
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
		if (target.secondsSincePing(in.tick()) == 0 && threats.enemy().isEmpty()) {
			cleanTick = in.tick();
			cleanX = target.plane.x;
			cleanY = target.plane.y;
		}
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
		watchCourse(self, in.tick());
		if (!screenFire(in, out) && !holdFire)
			fireControl(in, out);

		double v = self.surgeSpeed();
		double throttle = Kinematics.throttleFor(speed, v, self.hp());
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

	/** A torpedo leaves the tube slowly and needs a few hundred metres to pull its nose up. */
	private boolean tubesClear(SubmarineState self) {
		Vec3 p = self.pose().position();
		double h = self.pose().heading();
		for (double s = 40; s <= 420; s += 20) {
			double z = p.z() + Math.min(s, 90) * Math.sin(self.pose().pitch()) + 0.0004 * s * s;
			if (sea.terrain.elevationAt(p.x() + s * Math.sin(h), p.y() + s * Math.cos(h)) > z - 12)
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
			boolean disarmed = threats.enemyLaunches() >= MAGAZINE && incoming.isEmpty();
			if (self.torpedoesRemaining() == 0) {
				status = "WITHDRAW";
				wantHeading = brg + Math.PI;
				wantSpeed = distance < 3500 && !disarmed ? 13 : 8;
			} else if (threats.ownRunning() > 0 && !disarmed) {
				status = distance < 2900 ? "OPEN" : "SHADOW";
				wantHeading = brg + (distance < 2900 ? Math.PI : Math.PI / 2);
				wantSpeed = distance < 2900 ? 14 : 8;
			} else if (disarmed) {
				status = "FINISH";
				double t = Geo.clamp(distance / 15, 0, 120);
				wantHeading = headingTo(me, tick, target.plane.x + target.plane.vx * t * 0.5,
						target.plane.y + target.plane.vy * t * 0.5);
				wantSpeed = 12;
			} else {
				status = "CLOSE";
				double t = Geo.clamp(distance / 15, 0, 120);
				wantHeading = stalk(self, headingTo(me, tick, target.plane.x + target.plane.vx * t * 0.5,
						target.plane.y + target.plane.vy * t * 0.5));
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
		if (tick < holdUntil && incoming.isEmpty()) {
			// Our own interceptor is still idling behind us.
			status = "CLEAR";
			wantHeading = holdHeading;
			wantSpeed = 14;
			trapped = false;
		} else if (incoming.isEmpty() && threats.enemyLaunches() < MAGAZINE && !status.equals("OPEN")) {
			checkRetreat(self, tick);
			if (trapped) {
				double unseen = (tick - cleanTick) / 50.0;
				status = unseen < 9 ? "RESET" : "WARY";
				wantSpeed = unseen < 9 ? 11 : 15;
			}
		} else {
			trapped = false;
		}
		chooseCourse(self, wantHeading, wantSpeed, incoming, tick);
		planPing(in, out, incoming, distance);
	}

	/**
	 * Approach course. The enemy reaches farthest when we run straight at them, while our own
	 * torpedoes hardly mind being fired from the beam, so we slide in at an angle: as direct as
	 * possible, but never so close that a torpedo fired this moment could still catch us.
	 */
	private double stalk(SubmarineState self, double direct) {
		Vec3 me = self.pose().position();
		double ex = target.plane.x, ey = target.plane.y, evx = target.plane.vx, evy = target.plane.vy;
		double best = Double.NEGATIVE_INFINITY, choice = direct;
		for (int k = 0; k < 24; k++) {
			double h = direct + (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Geo.TWO_PI / 24;
			double x = me.x(), y = me.y(), n = self.pose().heading(), v = ATTACK_SPEED;
			double rate = 0.045, time = 24;
			for (double t = 0; t < time; t += 2) {
				n += Geo.clamp(Geo.turn(n, h), -2 * rate, 2 * rate);
				x += 2 * v * Math.sin(n);
				y += 2 * v * Math.cos(n);
			}
			double fx = ex + evx * time, fy = ey + evy * time;
			double facing = Geo.bearing(fx, fy, x, y);
			double danger = Kinematics.catchMargin(fx, fy, facing, 6, x, y, v * Math.sin(n), v * Math.cos(n), 4, 15);
			double chance = Kinematics.catchMargin(x, y, n, v, fx, fy, evx, evy, 1.5, 15);
			double score = Math.min(chance, SURE_SHOT) - 4 * Math.max(0, danger + SAFETY)
					- 60 * Math.abs(Geo.turn(direct, h)) - 25 * Math.abs(Geo.turn(heading, h));
			if (score > best) {
				best = score;
				choice = h;
			}
		}
		return Geo.wrap(choice);
	}

	/**
	 * Would we get away from the worst torpedo we could be missing? Every ping that shows the enemy
	 * and nothing else proves the water was clean at that moment. Whatever was fired since may be
	 * hidden behind a ridge, so we keep the option of outrunning it at all times.
	 */
	private void checkRetreat(SubmarineState self, long tick) {
		if (tick < nextRetreatCheck)
			return;
		nextRetreatCheck = tick + (trapped ? 50 : 75);
		Vec3 me = self.pose().position();
		double age = (tick - cleanTick) / 50.0;
		double range = Math.hypot(cleanX - me.x(), cleanY - me.y());
		double run = Math.max(0, age - 3) * Kinematics.TORPEDO_SPEED;
		if (!target.ranged() || range > 4400 || run > range + 400) {
			trapped = false;
			return;
		}
		double f = Math.min(run, Math.max(0, range - 250)) / Math.max(1, range);
		var shot = List.of(ThreatBoard.hypothetical(cleanX + (me.x() - cleanX) * f, cleanY + (me.y() - cleanY) * f, me,
				cleanTick));
		retreat = bestPlan(self, heading, shot, tick, trapped ? retreat : null, true);
		trapped = retreat.time < Kinematics.NEVER || retreat.closest < 150;
	}

	/** Picks the course closest to the wanted one that is safe from ground, border and torpedoes. */
	private void chooseCourse(
		SubmarineState self, double want, double wantSpeed, List<ThreatBoard.Track> incoming, long tick) {
		depth = WORK_DEPTH;
		if (!incoming.isEmpty()) {
			escape(self, want, incoming, tick);
			return;
		}
		plan = null;
		if (tick < holdUntil)
			depth = ESCAPE_DEPTH;
		if (trapped) {
			depth = ESCAPE_DEPTH;
			follow(self, retreat, wantSpeed);
			return;
		}
		int steps = 36;
		double bestScore = Double.NEGATIVE_INFINITY, bestHeading = want, bestGround = 0;
		for (int k = 0; k < steps; k++) {
			double offset = (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Geo.TWO_PI / steps;
			double h = Geo.wrap(want + offset);
			var e = Kinematics.rollout(self, Kinematics.steady(h), wantSpeed, wantSpeed, sea, incoming, tick, 90);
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
	 * Finds the course that postpones trouble the longest. Open water may only be reachable through
	 * winding channels, so besides plain headings we try the shortest routes to a spread of distant
	 * places. Running aground at full speed is as fatal as a torpedo, so both count alike.
	 */
	private void escape(SubmarineState self, double want, List<ThreatBoard.Track> incoming, long tick) {
		depth = ESCAPE_DEPTH;
		boolean explore = tick >= nextExplore || plan == null || plan.time < 40;
		if (explore)
			nextExplore = tick + 75;
		if (tick < holdUntil) {
			// An interceptor is waiting on our pursuer's line; turning now would bend that line.
			Plan ahead = judge(self, null, holdHeading, 15, 0, incoming, tick);
			if (Kinematics.canHold(self, holdHeading, (holdUntil - tick) / 50.0, sea)) {
				plan = ahead;
				follow(self, plan, 15);
				status = "SCREEN " + (holdUntil - tick) / 50;
				return;
			}
			holdUntil = 0;
		}
		plan = bestPlan(self, want, incoming, tick, plan, explore);
		follow(self, plan, 15);
		status = plan.time < Kinematics.NEVER ? "EVADE " + (int) plan.time : "OUTRUN";
	}

	private void follow(SubmarineState self, Plan p, double cruise) {
		Vec3 me = self.pose().position();
		heading = p.path != null
				? Kinematics.along(p.path).heading(me.x(), me.y(), 0, self.pose().heading())
				: p.heading;
		speed = Math.abs(Geo.turn(self.pose().heading(), heading)) > Kinematics.BIG_TURN
				? Math.min(cruise, p.turnSpeed)
				: cruise;
	}

	private Plan bestPlan(
		SubmarineState self, double want, List<ThreatBoard.Track> incoming, long tick, Plan current, boolean explore) {
		Vec3 me = self.pose().position();
		Plan best = null;
		if (current != null) {
			// Keep credit for the plan we are already on so we do not dither between equals.
			double[][] path = current.path == null ? null : Kinematics.trim(current.path, me.x(), me.y());
			best = judge(self, path, current.heading, current.turnSpeed, 10, incoming, tick);
		}
		for (int k = 0; k < 24; k++) {
			double h = k * Geo.TWO_PI / 24;
			double bias = -4 * Math.abs(Geo.turn(heading, h)) - 2 * Math.abs(Geo.turn(want, h));
			best = better(best, judge(self, null, h, 15, bias, incoming, tick));
		}
		if (explore) {
			var field = sea.explore(me.x(), me.y(), 3600);
			for (double[] goal : field.goals(3500, 450, 36)) {
				double[][] path = field.path(goal);
				if (path.length == 0)
					continue;
				var fast = judge(self, path, 0, 15, -3, incoming, tick);
				best = better(best, fast);
				if (fast.time < 90)
					best = better(best, judge(self, path, 0, Kinematics.TIGHT_TURN, -4, incoming, tick));
			}
		}
		return best;
	}

	/** One way out: a route or a plain heading, how fast to turn onto it, and how it is expected to go. */
	private record Plan(double[][] path, double heading, double turnSpeed, double score, double time, double closest) {
	}

	private Plan judge(
		SubmarineState self, double[][] path, double h, double turnSpeed, double bias,
		List<ThreatBoard.Track> incoming, long tick) {
		var course = path != null ? Kinematics.along(path) : Kinematics.steady(h);
		var e = Kinematics.rollout(self, course, 15, turnSpeed, sea, incoming, tick, 230);
		double score = escapeScore(e, self.torpedoesRemaining() > 0) + bias;
		if (target.valid()) {
			// The next salvo comes from the same place: prefer ending up far from it.
			Vec3 me = self.pose().position();
			double gained = Math.hypot(e.endX() - target.plane.x, e.endY() - target.plane.y) - target.distance(me);
			score += Geo.clamp(0.04 * gained, -80, 60);
		}
		return new Plan(path, h, turnSpeed, score, e.survival(), e.closest());
	}

	private static Plan better(Plan a, Plan b) {
		return a == null || b.score > a.score ? b : a;
	}

	/** Outrunning beats shooting the pursuer down, which beats putting off the inevitable. */
	private static double escapeScore(Kinematics.Escape e, boolean armed) {
		if (e.survival() >= Kinematics.NEVER)
			return 400 + 0.3 * Math.min(500, e.closest());
		// One hit leaves us crippled; the rocks or the border finish us.
		if (e.groundTime() < Kinematics.NEVER)
			return e.groundTime() - 12;
		return e.hitTime() + (armed && e.ambush() ? 150 : 0);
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
		else if (distance < 4200)
			wait = 5;
		else if (target.secondsSinceHeard(in.tick()) > 15)
			wait = 12;
		else
			wait = 15;
		if (idle >= wait) {
			out.activeSonarPing();
			threats.pinged(in.tick());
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
		// With our own salvo on its way, the rest is worth more as interceptors, until it is too late for those.
		boolean doomed = plan != null && !threats.enemy().isEmpty() && plan.time < (threats.ownRunning() > 0 ? 10 : 30);
		if (in.activeSonarReturns().isEmpty() || tick - lastShot < 500 || threats.ownRunning() > 0 && !doomed)
			return;
		if (target.secondsSincePing(tick) > 0.5 || target.sigma() > 150)
			return;
		Vec3 me = self.pose().position();
		if (target.distance(me) > 3300)
			return;
		double margin = Kinematics.catchMargin(me.x(), me.y(), self.pose().heading(), Math.max(0, self.surgeSpeed()),
				target.plane.x, target.plane.y, target.plane.vx, target.plane.vy, 1.5, 15);
		if (doomed ? margin > -250 : margin > SURE_SHOT && lineOpen(me)) {
			salvoLeft = Math.min(2, self.torpedoesRemaining());
			launch(in, out);
		}
	}

	/** Notes since when we have been running straight; pursuers run straight only as long as we do. */
	private void watchCourse(SubmarineState self, long tick) {
		double h = self.pose().heading();
		if (Math.abs(self.velocity().angular().z()) > 0.02 || Math.abs(Geo.turn(steadyHeading, h)) > 0.12) {
			steadyHeading = h;
			steadySince = tick;
		}
	}

	/**
	 * Lays an interceptor in the path of a torpedo that is going to run us down. In a long chase the
	 * pursuer's line is known to within a few metres; the interceptor drops back onto it and goes
	 * off as the pursuer passes, by which time we are well clear.
	 */
	private boolean screenFire(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		long tick = in.tick();
		if (plan == null || self.torpedoesRemaining() == 0 || tick - lastShot < 225 || in.activeSonarReturns().isEmpty())
			return false;
		if (plan.time >= Kinematics.NEVER && plan.closest > 130)
			return false;
		if (tick - steadySince < 300 || !tubesClear(self))
			return false;
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		ThreatBoard.Track prey = null;
		ThreatBoard.Line course = null;
		double nearest = 1e9;
		for (var t : threats.enemy()) {
			if (tick <= t.screenedUntil || t.lastPing != tick)
				continue;
			// Whatever an earlier interceptor did to it, only echoes from after that count.
			var line = t.line(Math.max(steadySince + 100, t.screenedUntil - 125), tick, me, g.x(), g.y());
			if (line == null || line.sigma() > 25)
				continue;
			var straight = line;
			Kinematics.Meeting m = null;
			for (int i = 0; i < 3; i++) {
				if (m != null)
					line = straight.bend(me.x(), me.y(), g.x(), g.y(), m.time());
				m = Kinematics.meeting(me.x(), me.y(), g.x(), g.y(), self.pose().heading(), line.x(), line.y(), line.vx(),
						line.vy());
			}
			// Waiting makes the meeting more certain, but it also comes closer to us.
			double bent = Math.abs(Geo.turn(Math.atan2(straight.vx(), straight.vy()), Math.atan2(line.vx(), line.vy())));
			double doubt = line.sigma() + 0.3 * m.time() + 90 * bent;
			if (doubt > (m.time() < 36 ? 60 : 28))
				continue;
			if (m.miss() < 10 && m.gap() > 100 && m.time() < 48 && t.distance(me) < nearest
					&& Kinematics.canHold(self, self.pose().heading(), m.time() + 1, sea)) {
				nearest = t.distance(me);
				prey = t;
				// Pursuers close the height difference in step with the range.
				double pass = depthIn(self, m.time())
						+ (line.z() - me.z()) * Math.min(1, m.gap() / Math.max(50, Math.hypot(line.x() - me.x(), line.y() - me.y())));
				course = line.reaching(pass, m.time());
				t.screenedUntil = tick + (long) (m.time() * 50) + 150;
			}
		}
		if (prey == null)
			return false;
		var m = new Mission(Mission.Kind.SCREEN, tick, course.x(), course.y(), course.z(), course.vx(), course.vy(),
				course.vz(), course.sigma(), me.x(), me.y(), me.z(), g.x(), g.y());
		if (!OpusTorpedo.roomBelow(sea.terrain, m) && me.z() > -Kinematics.DIP - 12) {
			prey.screenedUntil = -1;
			return false;
		}
		out.launchTorpedo(new TorpedoLaunchCommand(self.pose().heading(), 0, config.minFuseRadius(), m.encode()));
		threats.ownLaunch(tick, me, self.pose().heading(), Math.max(0, self.surgeSpeed()), prey);
		lastShot = tick;
		holdUntil = Math.max(holdUntil, prey.screenedUntil - 125);
		holdHeading = self.pose().heading();
		return true;
	}

	private boolean lineOpen(Vec3 me) {
		return Geo.ridge(sea.terrain, me.x(), me.y(), target.plane.x, target.plane.y, 20) < -25;
	}

	private void launch(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		var m = new Mission(Mission.Kind.HUNT, in.tick(), target.plane.x, target.plane.y, target.z(), target.plane.vx,
				target.plane.vy, 0, Geo.clamp(target.sigma(), 10, 600), me.x(), me.y(), me.z(), g.x(), g.y());
		out.launchTorpedo(new TorpedoLaunchCommand(Geo.bearing(me.x(), me.y(), target.plane.x, target.plane.y), 0,
				config.minFuseRadius(), m.encode()));
		threats.ownLaunch(in.tick(), me, self.pose().heading(), Math.max(0, self.surgeSpeed()), null);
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
		boolean onLeg = leg != null && plan == null && !trapped;
		double room = onLeg ? Math.hypot(leg[0] - p.x(), leg[1] - p.y()) + 150 : 1e9;
		return safeDepth(p.x(), p.y(), self.pose().heading(), self.velocity().angular().z(), self.surgeSpeed(), room,
				wanted);
	}

	private double safeDepth(double x, double y, double h, double rate, double speed, double room, double wanted) {
		double v = Math.max(2, speed);
		double climb = Math.max(0.8, 0.12 * v);
		double need = sea.peak(x, y) + Seabed.CLEARANCE;
		double step = 40, dt = step / v;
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

	/** Our depth some seconds from now if we keep running straight. */
	private double depthIn(SubmarineState self, double time) {
		Vec3 p = self.pose().position();
		double h = self.pose().heading(), v = self.surgeSpeed();
		double z = p.z(), rate = self.velocity().linear().z(), dt = 2;
		for (double t = 0; t < time; t += dt) {
			double goal = safeDepth(p.x() + v * t * Math.sin(h), p.y() + v * t * Math.cos(h), h, 0, v, 1e9, depth);
			rate += (Geo.clamp((goal - z) / 9, -2.5, 2.5) - rate) * 0.4;
			z += rate * dt;
		}
		return z;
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

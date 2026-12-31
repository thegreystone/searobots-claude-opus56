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
	static double SEARCH_SPEED = 12;
	/** High up we see over most ridges. */
	static double SEARCH_DEPTH = -50;
	private static final double ATTACK_SPEED = 8.5;
	static double CHASE = 8.5;
	/** How much the approach minds that a damaged hull cannot run as fast: 0 not at all, 1 fully. */
	static double HURT = 0;
	/** How much more margin a shot needs for every salvo that missed. */
	static double LESSON = 200;
	private int salvos;
	/** How much more doubt an interceptor may have while there are this many more torpedoes than pursuers. */
	static double LAX = 2, SPARE = 1;
	/** Seconds without a launch, for each torpedo the enemy may have left, after which we take it for empty. */
	static double QUIET = 1200;
	/** Seconds a torpedo runs before it starts pinging. */
	static double SILENT = 0;
	private static final double ASTERN = -4;
	/** Creeping out of a hollow among the shoals. */
	private static final double WADE_SPEED = 3, WADE_BACK = -2.5;
	private static final int WADE_LOOK = 90;
	/** Hull points a match may cost us on the ground that way. */
	private static final int WADE_WEAR = 120;
	/** Ticks on a steady course before an interceptor may be dropped behind us. */
	private static final int STEADY = 100;
	/** Part of the time until an interceptor meets its target during which our course still matters. */
	private static final double STRAIGHT = 0.6;
	/** Expected miss in metres that is still worth an interceptor: soon, and when it takes longer than half a minute. */
	private static final double MISS_SOON = 50, MISS_LATER = 45;
	/** Spare reach we want before shooting, in metres of tail chase. */
	static double SURE_SHOT = 0;
	/** Price of coming close to the edge of the arena while running, in seconds of survival per metre. */
	static double SKIM = 0.12;
	/** Worth of every second that ground hides us from our pursuers. */
	static double VEIL = 0;
	/** Distance an enemy torpedo should fall short by if fired at us right now. */
	static double SAFETY = 220;
	/** More of the same while there is time to let the enemy waste its torpedoes from too far away. */
	static double BAIT = 0;
	/** How much we like to come in at an angle once within reach, in metres per radian. */
	static double OBLIQUE = 0;
	/** Minutes after which we stop waiting for that, and how long it takes to come down to the minimum. */
	static double PATIENCE = 50, HURRY = 40;
	/** Where we got stuck, while leaving it; and how often we backed up around the anchor lately. */
	private double[] snag;
	private Plan breakPlan;
	private long breakUntil, nextBreak, anchorTick;
	private double anchorX, anchorY;
	private int backs;
	private boolean breaking, sternway;
	private double exit;
	private long nextExit;
	private static final double TURN_SPEED = 3.5;
	static double SNAGS = 1, SNAG_TIME = 2500;
	/** Chasing someone who has nothing left to shoot with. */
	static double FINISH_SPEED = 15, FINISH_LEAD = 1;
	private static final int MAGAZINE = 8;
	/** Whether to ram an enemy once neither side has torpedoes left. */
	static double RAM = 1;
	/** Where to start creeping up on an enemy in tight waters, how fast, seconds of clear water behind them, highest ground on the way. */
	static double NARROWS = 1200, CREEP = 6, REACH = 3, CREST = -58;
	/** Hull we lost by colliding with the enemy, who lost the same; and our hull a moment ago. */
	private double bumps;
	private int hull = 1000;

	private MatchConfig config;
	Seabed sea;
	Hunt hunt;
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
	/** Test switch: interceptors only. */
	boolean holdFire;
	private double steadyHeading;
	private long steadySince;
	/** While an interceptor is out we keep course and speed, or our pursuer would leave its predicted path. */
	private long holdUntil;
	private double holdHeading, holdSpeed, holdDepth;
	/** Until when we run straight at any price to let interceptors meet what is coming. */
	private long standUntil, nextStand;
	/** Nanoseconds spent thinking in this match. */
	private long spent;
	private double[][] wade;
	/** The water we are creeping out of on purpose, zero if we just want to get free. */
	private int leaving;
	private long nextCross;
	private boolean sternFirst, gently;
	private int scraped, wadeHull;
	private long afloat, nextWade, wadeMoved, wadeBack;
	private long asternUntil;
	/** Where the last ping went out, until we know its result. */
	private Vec3 pingedAt;
	private long nextSpread, nextGoal;
	private double[] searchGoal, crossingAt;
	/** Ticks without getting any closer to a crossing after which we make for it at a crawl. */
	static double DOOR_WAIT = 4500;
	private double doorGap;
	private long doorTick;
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
	private long nextExplore, nextFan;
	private int pursuers;
	private long nextStalk;
	private double stalkHeading;
	private int hits, tooFast;
	private boolean crippled;
	private static final double CRIPPLED_SPEED = 9;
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
		hunt = new Hunt(sea);
		pingedAt = null;
		nextSpread = 0;
		nextGoal = 0;
		searchGoal = null;
		target = new TargetTracker();
		threats = new ThreatBoard();
		started = false;
		spent = 0;
		nextDecision = 0;
		lastPing = -10_000;
		lastShot = -10_000;
		salvoLeft = 0;
		salvos = 0;
		steadyHeading = 0;
		steadySince = 0;
		holdUntil = 0;
		standUntil = 0;
		nextStand = 0;
		asternUntil = 0;
		wade = null;
		nextCross = 0;
		afloat = 0;
		scraped = 0;
		leg = null;
		hits = 0;
		tooFast = 0;
		crippled = false;
		hitTick = Long.MIN_VALUE / 2;
		objective = 0;
		plan = null;
		retreat = null;
		trapped = false;
		nextExplore = 0;
		nextFan = 0;
		pursuers = 0;
		nextStalk = 0;
		nextRetreatCheck = 0;
		cleanTick = Long.MIN_VALUE / 2;
		snag = null;
		breakPlan = null;
		anchorTick = 0;
		backs = 0;
	}

	@Override
	public void setObjectives(List<StrategicWaypoint> mandatory) {
		objectives = mandatory == null ? List.of() : List.copyOf(mandatory);
		objective = 0;
	}

	@Override
	public void onTick(SubmarineInput in, SubmarineOutput out) {
		long begin = System.nanoTime();
		act(in, out);
		spent += System.nanoTime() - begin;
	}

	/**
	 * Stretches planning intervals once we have used a good part of the league's 30 s of CPU per match.
	 * Normal matches never get there.
	 */
	private long pace(int ticks) {
		return spent < 13e9 ? ticks : spent < 19e9 ? 2L * ticks : 5L * ticks;
	}

	private void act(SubmarineInput in, SubmarineOutput out) {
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
		updateHunt(in);
		for (ExplosionEvent e : in.explosionEvents()) {
			if (e.ownTorpedo() && e.submarineHit() && e.rangeMetres() > 60) {
				hits++;
				hitTick = in.tick();
				tooFast = 0;
			}
		}
		watchTarget(in.tick());
		if (self.hp() < hull && target.valid() && target.distance(me) < 150)
			bumps += hull - self.hp();
		hull = self.hp();

		if (in.tick() >= nextDecision) {
			decide(in, out);
			nextDecision = in.tick() + pace(threats.enemy().isEmpty() ? 25 : 15);
		}
		watchCourse(self, in.tick());
		if (!in.activeSonarReturns().isEmpty()) {
			Vec3 g = in.groundVelocity();
			threats.study(in.tick(), self.pose().position(), g.x(), g.y());
		}
		if (!meetFire(in, out) && !screenFire(in, out) && !holdFire)
			fireControl(in, out);

		double v = self.surgeSpeed();
		double throttle = speed < 0 ? Geo.clamp(0.5 * (speed - v), -1, 0) : Kinematics.throttleFor(speed, v, self.hp());
		if (in.tick() % 10 == 0 || Double.isNaN(orderedDepth))
			orderedDepth = wade != null ? wadeDepth(self) : safeDepth(self, depth);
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
			boolean disarmed = incoming.isEmpty() && dry(tick);
			if (RAM > 1 || disarmed && canRam(self)) {
				status = "RAM";
				ram(self, tick);
				wantHeading = heading;
				wantSpeed = speed;
			} else if (self.torpedoesRemaining() == 0) {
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
				wantHeading = headingTo(me, tick, target.plane.x + target.plane.vx * t * FINISH_LEAD,
						target.plane.y + target.plane.vy * t * FINISH_LEAD);
				wantSpeed = FINISH_SPEED;
			} else {
				status = "CLOSE";
				double t = Geo.clamp(distance / 15, 0, 120);
				double direct = headingTo(me, tick, target.plane.x + target.plane.vx * t * 0.5,
						target.plane.y + target.plane.vy * t * 0.5);
				if (tick >= nextStalk) {
					nextStalk = tick + pace(50);
					stalkHeading = stalk(self, direct, safety(tick));
				}
				wantHeading = stalkHeading;
				wantSpeed = attackSpeed(me);
			}
		} else {
			status = "SEARCH";
			if (tick >= nextGoal || searchGoal == null || Math.hypot(searchGoal[0] - me.x(), searchGoal[1] - me.y()) < 150) {
				nextGoal = tick + pace(1000);
				searchGoal = hunt.goal(me.x(), me.y(), SEARCH_DEPTH, SEARCH_SPEED, tick / 50.0, tick < nextCross || scraped >= WADE_WEAR);
				if (searchGoal == null)
					searchGoal = new double[] {0, 0};
				crossingAt = null;
			}
			double[] next = searchGoal;
			int here = sea.water(me.x(), me.y());
			if (wade == null && here > 0 && tick >= nextCross && sea.water(next[0], next[1]) != here) {
				if (crossingAt == null) {
					crossingAt = sea.door(me.x(), me.y(), next[0], next[1]);
					// A long way round deserves some persistence.
					nextGoal = tick + 40_000;
					doorGap = 1e9;
				}
				double[] door = crossingAt;
				if (door != null) {
					next = door;
					double gap = Math.hypot(door[0] - me.x(), door[1] - me.y());
					if (gap < doorGap - 30) {
						doorGap = gap;
						doorTick = tick;
					}
					// It may lie up a creek too narrow for ordinary running, then we creep in from where we are.
					if ((gap < 420 || tick - doorTick > (gap < 1500 ? DOOR_WAIT : 8 * DOOR_WAIT)) && scraped < WADE_WEAR)
						cross(self, here, tick);
				}
			}
			wantHeading = headingTo(me, tick, next[0], next[1]);
			wantSpeed = SEARCH_SPEED;
		}
		wantHeading = Geo.wrap(wantHeading);
		if (tick < holdUntil && incoming.isEmpty()) {
			// Our own interceptor is still idling behind us.
			status = "CLEAR";
			wantHeading = holdHeading;
			wantSpeed = 14;
			trapped = false;
		} else if (incoming.isEmpty() && !dry(tick) && !status.equals("OPEN") && !status.equals("RAM")) {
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
	 * Has the enemy fired everything it had? We may have missed a launch or two, but nobody who can
	 * still shoot waits forever.
	 */
	private boolean dry(long tick) {
		int left = MAGAZINE - threats.enemyLaunches();
		return left <= 0 || left < MAGAZINE && (tick - threats.lastLaunch()) / 50.0 > QUIET * left;
	}

	/**
	 * A collision costs both sides the same, about three times the square of the relative speed, so
	 * whoever has more hull left wins it. At worst both go down, which is no worse than a match
	 * nobody can win any more.
	 */
	private boolean canRam(SubmarineState self) {
		return RAM > 0 && (self.torpedoesRemaining() == 0 || crippled) && threats.ownRunning() == 0 && self.hp() > 200
				&& self.hp() >= (hits == 0 ? 1000 : crippled ? 500 : 800) - bumps;
	}

	/** Heads for where the enemy will be, just fast enough for a blow that we survive ourselves. */
	private void ram(SubmarineState self, long tick) {
		Vec3 me = self.pose().position();
		double x = target.plane.x, y = target.plane.y, vx = target.plane.vx, vy = target.plane.vy, time = 0;
		for (int i = 0; i < 4; i++)
			time = Math.min(90, Math.hypot(x + vx * time - me.x(), y + vy * time - me.y()) / 15);
		double gx = x + vx * time, gy = y + vy * time;
		double d = target.distance(me);
		boolean near = d < 500 || d < NARROWS && sea.peakAlong(me.x(), me.y(), x, y) < CREST;
		heading = near ? Geo.bearing(me.x(), me.y(), gx, gy) : headingTo(me, tick, gx, gy);
		speed = d < NARROWS && !near ? creep() : 15;
		if (near) {
			double cap = Math.sqrt((self.hp() - 30) / 3.3);
			while (speed > 5 && Math.hypot(speed * Math.sin(heading) - vx, speed * Math.cos(heading) - vy) > cap)
				speed -= 1;
		}
	}

	/**
	 * The enemy may lie where there is no water behind them. Then it is enough if the way is clear as
	 * far as they are, at a speed that lets us stop there.
	 */
	private boolean charge(SubmarineState self, long tick) {
		double d = target.distance(self.pose().position()), most = speed;
		if (d > NARROWS)
			return false;
		for (double v = most; v >= 4.5; v = v > 10 ? 10 : v - 2.5) {
			var e = Kinematics.rollout(self, Kinematics.steady(heading), v, v, sea, List.of(), tick, 90);
			if (e.groundTime() >= 90 || !e.border() && v <= 10 && e.groundTime() > d / v + REACH) {
				speed = v;
				return true;
			}
		}
		speed = Math.min(most, creep());
		return false;
	}

	/** Slow enough for tight turns, but not slower than the enemy. */
	private double creep() {
		return Math.min(15, CREEP + target.plane.speedOverGround());
	}

	/** Whoever has slipped away from us before will do so again: the next salvo has to be a better one. */
	private double sureShot() {
		return SURE_SHOT + LESSON * Math.max(0, salvos - hits);
	}

	/** Slow and attentive, unless they are running away: then they have to turn round before they can shoot. */
	private double attackSpeed(Vec3 me) {
		double dx = target.plane.x - me.x(), dy = target.plane.y - me.y();
		double away = (dx * target.plane.vx + dy * target.plane.vy) / Math.max(1, Math.hypot(dx, dy));
		return ATTACK_SPEED + (CHASE - ATTACK_SPEED) * Geo.clamp((away - 4) / 4, 0, 1);
	}

	/** How far an enemy torpedo should fall short; less as time runs out. */
	private double safety(long tick) {
		return SAFETY + BAIT * Geo.clamp(1 - (tick / 3000.0 - PATIENCE) / HURRY, 0, 1);
	}

	/**
	 * Approach course. The enemy reaches farthest when we run straight at them, while our own
	 * torpedoes hardly mind being fired from the beam, so we slide in at an angle: as direct as
	 * possible, but never so close that a torpedo fired this moment could still catch us.
	 */
	private double stalk(SubmarineState self, double direct, double safety) {
		Vec3 me = self.pose().position();
		double ex = target.plane.x, ey = target.plane.y, evx = target.plane.vx, evy = target.plane.vy;
		double best = Double.NEGATIVE_INFINITY, choice = direct, cruise = attackSpeed(me);
		double sure = sureShot();
		double flight = 15 + HURT * (Helm.topSpeed(self.hp()) - 15);
		// Whoever is caught bow on needs half a circle before the running starts.
		double oblique = OBLIQUE * Geo.clamp((3900 - target.distance(me)) / 500, 0, 1);
		for (int k = 0; k < 24; k++) {
			double h = direct + (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Geo.TWO_PI / 24;
			double x = me.x(), y = me.y(), n = self.pose().heading(), v = cruise;
			double rate = 0.045, time = 24;
			for (double t = 0; t < time; t += 2) {
				n += Geo.clamp(Geo.turn(n, h), -2 * rate, 2 * rate);
				x += 2 * v * Math.sin(n);
				y += 2 * v * Math.cos(n);
			}
			double fx = ex + evx * time, fy = ey + evy * time;
			double facing = Geo.bearing(fx, fy, x, y);
			double danger = Kinematics.catchMargin(fx, fy, facing, 6, x, y, v * Math.sin(n), v * Math.cos(n), 4, flight);
			double chance = Kinematics.catchMargin(x, y, n, v, fx, fy, evx, evy, 1.5, targetTop());
			double score = Math.min(chance, sure) - 4 * Math.max(0, danger + safety)
					- 60 * Math.abs(Geo.turn(direct, h)) + oblique * Math.min(1.2, Math.abs(Geo.turn(direct, h))) - 25 * Math.abs(Geo.turn(heading, h));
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
		nextRetreatCheck = tick + pace(trapped ? 50 : 75);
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
		if (retreat != null) {
			// The way out found last time usually still works.
			Plan known = judge(self, trimmed(retreat, me), retreat.heading, retreat.turnSpeed, 0, shot, tick);
			if (known.safe()) {
				retreat = known;
				trapped = false;
				return;
			}
		}
		retreat = bestPlan(self, heading, shot, tick, trapped ? retreat : null, true, true);
		trapped = !retreat.safe();
	}

	/** Picks the course closest to the wanted one that is safe from ground, border and torpedoes. */
	private void chooseCourse(
		SubmarineState self, double want, double wantSpeed, List<ThreatBoard.Track> incoming, long tick) {
		depth = status.equals("SEARCH") ? SEARCH_DEPTH : status.equals("RAM") ? Math.min(-8, target.z()) : WORK_DEPTH;
		if (!incoming.isEmpty()) {
			wade = null;
			escape(self, want, incoming, tick);
			return;
		}
		plan = null;
		if (wade != null && wading(self, tick))
			return;
		if (tick < holdUntil)
			depth = holdDepth;
		// Not worth running aground for a torpedo that may not even exist.
		if (trapped && retreat.ground > 40) {
			depth = ESCAPE_DEPTH;
			follow(self, retreat, wantSpeed);
			return;
		}
		if (status.equals("RAM")) {
			if (tick >= asternUntil && charge(self, tick))
				return;
			wantSpeed = speed;
		}
		if (breakOut(self, tick))
			return;
		Heading best = clearest(self, want, wantSpeed, incoming, tick);
		boolean backing = tick < asternUntil;
		if (best.ground < 60 && wantSpeed > Kinematics.TIGHT_TURN) {
			Heading slow = clearest(self, want, Kinematics.TIGHT_TURN, incoming, tick);
			if (slow.ground > best.ground)
				best = slow;
		}
		// Dead end: back out, swinging the bow towards where we want to go, until there is room to turn.
		if (backing ? best.ground < 90 : best.ground < 35) {
			double here = self.pose().heading();
			boolean swing = Kinematics.canBack(self, want, sea);
			if (swing || Kinematics.canBack(self, here, sea)) {
				if (!backing) {
					asternUntil = tick + 7500;
					backs++;
				}
				heading = swing ? want : here;
				speed = ASTERN;
				depth = self.pose().position().z();
				status = "ASTERN";
				return;
			}
		}
		asternUntil = 0;
		if (best.ground >= 12 || Math.abs(self.surgeSpeed()) > 0.5)
			afloat = tick;
		if (tick - afloat > 1000 && scraped < WADE_WEAR) {
			// No course and no way back for 20 s: we are lying in a hollow.
			afloat = tick;
			leaving = 0;
			wade = sea.wade(self.pose().position().x(), self.pose().position().y(), 0);
			nextWade = tick;
			wadeHull = self.hp();
			wadeMoved = tick;
			wadeBack = 0;
			sternFirst = false;
			if (wade != null && wading(self, tick))
				return;
		}
		heading = best.heading;
		Vec3 me = self.pose().position();
		if (best.ground < 12 && sea.boundary(me.x(), me.y()) < 260) {
			// Lying still near the edge, the current may carry us out. Anything that leads back inside will do.
			heading = Geo.bearing(me.x(), me.y(), 0, 0);
			speed = Math.abs(Geo.turn(self.pose().heading(), heading)) < 1.6 ? 4 : ASTERN;
			depth = Math.max(me.z(), ESCAPE_DEPTH);
			status = "EDGE";
			return;
		}
		// Boxed in: slow down to buy time for the turn.
		speed = best.ground < 12 ? 0 : best.ground < 80 ? Math.min(wantSpeed, 5.5) : wantSpeed;
	}

	/**
	 * Notices when we keep nosing into the same dead end, because the route we want looks open but
	 * is not. Then we leave for good: far away along a way we can really sail.
	 */
	private boolean breakOut(SubmarineState self, long tick) {
		Vec3 me = self.pose().position();
		if (Math.hypot(me.x() - anchorX, me.y() - anchorY) > 400) {
			anchorX = me.x();
			anchorY = me.y();
			anchorTick = tick;
			backs = 0;
		}
		if (snag == null) {
			if (SNAGS <= 0 || backs < SNAGS || tick - anchorTick < SNAG_TIME)
				return false;
			snag = new double[] {me.x(), me.y()};
			breakUntil = tick + 30_000;
			exit = self.pose().heading();
			nextExit = 0;
			sternway = self.surgeSpeed() < 0;
			breakPlan = null;
			breaking = false;
			nextBreak = 0;
			sea.avoid(me.x(), me.y(), 350);
			searchGoal = null;
			nextGoal = 0;
			leg = null;
		}
		if (tick > breakUntil || Math.hypot(me.x() - snag[0], me.y() - snag[1]) > 1000) {
			snag = null;
			breakPlan = null;
			backs = 0;
			anchorTick = tick;
			return false;
		}
		if (tick >= nextBreak) {
			nextBreak = tick + pace(100);
			breakPlan = bestPlan(self, heading, List.of(), tick, breakPlan, true, true);
		}
		// Setting out takes a way that is clear for long, going on only one that is not failing.
		breaking = breakPlan.ground >= (breaking ? 45 : 110);
		if (!breaking)
			return turnAbout(self, tick);
		asternUntil = 0;
		depth = ESCAPE_DEPTH;
		status = "BREAK";
		follow(self, breakPlan, 11);
		return true;
	}

	/** Turns round in a narrow place, to and fro like a car in a street, until the bow points to open water. */
	private boolean turnAbout(SubmarineState self, long tick) {
		Vec3 me = self.pose().position();
		double now = self.pose().heading();
		if (tick >= nextExit) {
			nextExit = tick + 1000;
			double most = Double.NEGATIVE_INFINITY;
			double old = exit;
			for (int k = 0; k < 36; k++) {
				double h = Geo.wrap(k * Geo.TWO_PI / 36);
				double score = sea.clear(me.x(), me.y(), h, 800) - 60 * Math.abs(Geo.turn(now, h)) - 60 * Math.abs(Geo.turn(old, h));
				if (score > most) {
					most = score;
					exit = h;
				}
			}
		}
		if (sea.clear(me.x(), me.y(), exit, 400) < 400)
			return false;
		int ahead = Kinematics.room(self, exit, TURN_SPEED, sea), astern = Kinematics.room(self, exit, ASTERN, sea);
		// Each change of direction costs half a minute, and stopping almost as much.
		if (sea.boundary(me.x(), me.y()) < 150)
			sternway = Math.abs(Geo.turn(now, Geo.bearing(me.x(), me.y(), 0, 0))) > Math.PI / 2;
		else if (sternway ? astern < 18 && ahead > astern : ahead < 22 && astern > ahead)
			sternway = !sternway;
		heading = exit;
		speed = sternway ? ASTERN : TURN_SPEED;
		depth = Math.max(me.z(), -50);
		asternUntil = 0;
		status = "TURN";
		return true;
	}

	/** Sets out over the shoals into the next water. */
	private void cross(SubmarineState self, int here, long tick) {
		Vec3 me = self.pose().position();
		leaving = here;
		wade = sea.wade(me.x(), me.y(), here);
		afloat = nextWade = wadeMoved = tick;
		wadeHull = self.hp();
		wadeBack = 0;
		sternFirst = false;
		if (wade == null) {
			// Nothing the hull fits through.
			nextCross = tick + 30_000;
			searchGoal = null;
		}
	}

	/** Creeps along the way out of a hollow, close to the surface; false once we are through. */
	private boolean wading(SubmarineState self, long tick) {
		Vec3 me = self.pose().position();
		if (sea.open(me.x(), me.y()) && (leaving == 0 || sea.water(me.x(), me.y()) != leaving) || tick - afloat > 45_000) {
			afloat = tick;
			wade = null;
			return false;
		}
		// Lying still for the rest of the match beats grinding ourselves to pieces.
		scraped += Math.max(0, wadeHull - self.hp());
		wadeHull = self.hp();
		if (scraped >= WADE_WEAR) {
			wade = null;
			return false;
		}
		if (Math.abs(self.surgeSpeed()) > 0.3)
			wadeMoved = tick;
		if (tick - wadeMoved > 1000) {
			// Wedged: push the other way for a while, whatever the chart says.
			wadeMoved = tick;
			boolean astern = sternFirst || tick < wadeBack;
			sternFirst = false;
			wadeBack = astern ? tick : tick + 1500;
			nextWade = tick + 1500;
			gently = true;
		}
		if (tick >= nextWade) {
			nextWade = tick + (leaving == 0 ? 250 : 500);
			double[][] way = sea.wade(me.x(), me.y(), leaving);
			if (way != null)
				wade = way;
			// Out stern first where there is no room to turn, otherwise back up as far as the turn needs.
			double best = wadeScore(self, WADE_LOOK) - (sternFirst ? 0 : 8);
			boolean stern = true;
			for (int back = 0; back <= 80; back += back < 20 ? 5 : 10) {
				double score = wadeScore(self, back) - (!sternFirst && wadeBack > tick == back > 0 ? 0 : 4);
				if (score > best) {
					best = score;
					stern = false;
					wadeBack = tick + 50 * back;
				}
			}
			sternFirst = stern;
			gently = best < 25;
		}
		int i = ahead(me.x(), me.y(), 0);
		heading = Geo.wrap(Geo.bearing(me.x(), me.y(), wade[i][0], wade[i][1]) + (sternFirst ? Math.PI : 0));
		status = "WADE";
		speed = (sternFirst || tick < wadeBack ? WADE_BACK : WADE_SPEED) * (gently ? 0.5 : 1);
		return true;
	}

	/** The point of the way out to steer for: 45 m or more ahead. */
	private int ahead(double x, double y, int from) {
		int i = from;
		while (i < wade.length - 1 && Math.hypot(wade[i][0] - x, wade[i][1] - y) < 45)
			i++;
		return i;
	}

	/**
	 * Seconds we get along the way out before touching ground if we first back up for a while,
	 * swinging the bow; {@link #WADE_LOOK} seconds of it means stern first all the way.
	 */
	private double wadeScore(SubmarineState self, int back) {
		Vec3 p = self.pose().position();
		double x = p.x(), y = p.y(), h = self.pose().heading(), v = self.surgeSpeed(), rate = self.velocity().angular().z();
		int i = 0;
		boolean touching = !sea.clears(x, y, h);
		boolean stern = back == WADE_LOOK;
		double cost = stern ? 0 : back;
		for (int t = 0; t < (stern ? WADE_LOOK : back + WADE_LOOK); t++) {
			v += Geo.clamp((t < back ? WADE_BACK : WADE_SPEED) - v, -0.15, 0.15);
			i = ahead(x, y, i);
			double most = Helm.maxTurnRate(v, self.hp());
			double want = Geo.clamp(0.1 * Geo.turn(h, Geo.bearing(x, y, wade[i][0], wade[i][1]) + (stern ? Math.PI : 0)), -most,
					most);
			rate += (want - rate) / 8;
			h += rate;
			x += v * Math.sin(h);
			y += v * Math.cos(h);
			if (sea.clears(x, y, h))
				touching = false;
			else if (!touching || t > 15)
				return t - 1.3 * cost;
			if (i == wade.length - 1 && sea.open(x, y))
				return WADE_LOOK - 0.3 * cost - 0.1 * t;
		}
		return WADE_LOOK - 0.3 * cost - 0.05 * Math.hypot(wade[i][0] - x, wade[i][1] - y);
	}

	/** Just above the ground we are about to cross, but never quite at the surface. */
	private double wadeDepth(SubmarineState self) {
		Vec3 p = self.pose().position();
		double h = self.pose().heading(), top = -5000;
		for (double s = -60; s <= 90; s += 15)
			top = Math.max(top, sea.shallowest(p.x() + s * Math.sin(h), p.y() + s * Math.cos(h)));
		for (int i = 0; i < Math.min(wade.length, 5); i++)
			top = Math.max(top, sea.shallowest(wade[i][0], wade[i][1]));
		return Geo.clamp(top + 16, -60, -2);
	}

	/** A course and how many seconds it stays clear of ground and border. */
	private record Heading(double heading, double ground) {
	}

	/** The course closest to the wanted one that stays clear for a minute and a half, or else the longest. */
	private Heading clearest(
		SubmarineState self, double want, double speed, List<ThreatBoard.Track> incoming, long tick) {
		int steps = 36;
		double bestScore = Double.NEGATIVE_INFINITY, bestHeading = want, bestGround = 0;
		for (int k = 0; k < steps; k++) {
			double offset = (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * Geo.TWO_PI / steps;
			double h = Geo.wrap(want + offset);
			var e = Kinematics.rollout(self, Kinematics.steady(h), speed, speed, sea, incoming, tick, 90);
			double score = -10 * Math.abs(offset) - 6 * Math.abs(Geo.turn(heading, h));
			if (e.groundTime() < 90)
				score -= (e.border() ? 130 : 30) + 0.12 * Geo.sq(90 - e.groundTime());
			if (score > bestScore) {
				bestScore = score;
				bestHeading = h;
				bestGround = e.groundTime();
			}
			if (k == 0 && e.groundTime() >= 90)
				break;
		}
		return new Heading(bestHeading, bestGround);
	}

	/**
	 * Finds the course that postpones trouble the longest. Open water may only be reachable through
	 * winding channels, so besides plain headings we try the shortest routes to a spread of distant
	 * places. Running aground at full speed is as fatal as a torpedo, so both count alike.
	 */
	private void escape(SubmarineState self, double want, List<ThreatBoard.Track> incoming, long tick) {
		depth = ESCAPE_DEPTH;
		boolean failing = plan == null || plan.time < Kinematics.NEVER;
		boolean explore = tick >= nextExplore || plan == null;
		if (explore)
			nextExplore = tick + pace(failing && plan != null && plan.time < 40 ? 30 : 75);
		boolean fan = explore || tick >= nextFan || incoming.size() != pursuers;
		if (fan)
			nextFan = tick + pace(failing ? 30 : 60);
		pursuers = incoming.size();
		if (tick < holdUntil) {
			// An interceptor is waiting on our pursuer's line; turning now would bend that line.
			Plan ahead = judge(self, null, holdHeading, holdSpeed, 0, incoming, tick);
			if (Kinematics.canHold(self, holdHeading, (holdUntil - tick) / 50.0, sea)) {
				plan = ahead;
				follow(self, plan, holdSpeed);
				depth = holdDepth;
				status = "SCREEN " + (holdUntil - tick) / 50;
				return;
			}
			holdUntil = 0;
		}
		if (tick < standUntil) {
			if (canMeet(self, incoming, tick)) {
				heading = holdHeading;
				speed = holdSpeed;
				depth = holdDepth;
				status = "STAND";
				return;
			}
			standUntil = 0;
		}
		plan = bestPlan(self, want, incoming, tick, plan, fan, explore);
		if (plan.time < 130 && !plan.ambush && tick >= nextStand && canMeet(self, incoming, tick)) {
			// No way out and no room to drop an interceptor behind us: hold still and shoot them down head-on.
			standUntil = tick + 2200;
			nextStand = tick + 3500;
			holdHeading = Geo.wrap(self.pose().heading() + 7 * self.velocity().angular().z());
			holdSpeed = Geo.clamp(self.surgeSpeed(), 5, 15);
			holdDepth = Geo.clamp(self.pose().position().z() + 4 * self.velocity().linear().z(), WORK_DEPTH, ESCAPE_DEPTH);
			heading = holdHeading;
			speed = holdSpeed;
			depth = holdDepth;
			status = "STAND";
			return;
		}
		Vec3 me = self.pose().position();
		double out = Geo.bearing(0, 0, me.x(), me.y());
		if (plan.ground < 30 && sea.boundary(me.x(), me.y()) < 320 && Math.abs(Geo.turn(self.pose().heading(), out)) < 1.3
				&& Kinematics.canBack(self, out, sea)) {
			// Bow to the edge and no room to turn: whatever hits us costs less than leaving the arena.
			heading = out;
			speed = ASTERN;
			status = "EDGE";
			return;
		}
		follow(self, plan, 15);
		status = plan.time < Kinematics.NEVER ? "EVADE " + (int) plan.time : "OUTRUN";
	}

	/** Could an interceptor launched in the next few seconds still meet the nearest torpedo well away from us? */
	private boolean canMeet(SubmarineState self, List<ThreatBoard.Track> incoming, long tick) {
		if (self.torpedoesRemaining() == 0)
			return false;
		Vec3 me = self.pose().position();
		// A turn takes a while to stop.
		double h = tick < standUntil ? holdHeading : self.pose().heading() + 7 * self.velocity().angular().z();
		double v = Math.max(3, self.surgeSpeed()), vx = v * Math.sin(h), vy = v * Math.cos(h);
		ThreatBoard.Track near = null;
		for (var t : incoming) {
			if (t.met < 2 && t.pings > 0 && (near == null || t.distance(me) < near.distance(me)))
				near = t;
		}
		if (near == null || near.distance(me) > 1850)
			return false;
		var g = near.guess(me, vx, vy);
		// Allow some time for measuring its path.
		double wait = tick < standUntil || near.pings > 2 ? 4 : 9;
		var m = Kinematics.encounter(me.x() + vx * wait, me.y() + vy * wait, vx, vy, h, g.x() + g.vx() * wait,
				g.y() + g.vy() * wait, g.vx(), g.vy());
		boolean standing = tick < standUntil;
		return m.miss() < (standing ? 40 : 12) && m.gap() > (standing ? 110 : 140) && m.time() < 45 && Kinematics.canHold(self, h, wait + STRAIGHT * m.time() + 1, sea);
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

	/** Drops the part of a plan's route that we have already covered. */
	private static double[][] trimmed(Plan p, Vec3 me) {
		return p.path == null ? null : Kinematics.trim(p.path, me.x(), me.y());
	}

	/**
	 * @param fan
	 *            also try all plain headings
	 * @param explore
	 *            also try the channels leading to open water; the most expensive part
	 */
	private Plan bestPlan(
		SubmarineState self, double want, List<ThreatBoard.Track> incoming, long tick, Plan current, boolean fan,
		boolean explore) {
		Vec3 me = self.pose().position();
		Plan best = null;
		if (current != null) {
			// Keep credit for the plan we are already on so we do not dither between equals.
			best = judge(self, trimmed(current, me), current.heading, current.turnSpeed, 10, incoming, tick);
			// A stretch for an interceptor is only worth something if we actually get to run it.
			if (current.ambush && best.ambush)
				best = best.favoured(70);
		}
		for (int k = 0; k < 24 && (fan || best == null); k++) {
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
	private record Plan(double[][] path, double heading, double turnSpeed, double score, double time, double ground,
		double closest, boolean ambush) {
		Plan favoured(double bonus) {
			return new Plan(path, heading, turnSpeed, score + bonus, time, ground, closest, ambush);
		}

		boolean safe() {
			return time >= Kinematics.NEVER && closest >= 150;
		}
	}

	private Plan judge(
		SubmarineState self, double[][] path, double h, double turnSpeed, double bias,
		List<ThreatBoard.Track> incoming, long tick) {
		var course = path != null ? Kinematics.along(path) : Kinematics.steady(h);
		var e = Kinematics.rollout(self, course, 15, turnSpeed, sea, incoming, tick, 230);
		// Along the edge there is only one way to turn, and one mistake loses the match.
		double score = escapeScore(e, self.torpedoesRemaining() > 0) + bias - SKIM * Math.max(0, 450 - e.edge());
		// A torpedo that has not seen us for a while rarely finds us again.
		if (e.survival() < Kinematics.NEVER || e.closest() < 130)
			score += VEIL * Geo.clamp(e.veil() - 8, 0, 32);
		if (snag != null && incoming.isEmpty()) {
			score += 0.2 * Math.min(1500, Math.hypot(e.endX() - snag[0], e.endY() - snag[1]));
		} else if (target.valid()) {
			// The next salvo comes from the same place: prefer ending up far from it.
			Vec3 me = self.pose().position();
			double gained = Math.hypot(e.endX() - target.plane.x, e.endY() - target.plane.y) - target.distance(me);
			score += Geo.clamp(0.04 * gained, -80, 60);
		}
		return new Plan(path, h, turnSpeed, score, e.survival(), e.groundTime(), e.closest(), e.ambush());
	}

	private static Plan better(Plan a, Plan b) {
		return a == null || b.score > a.score ? b : a;
	}

	/** Outrunning beats shooting the pursuer down, which beats putting off the inevitable. */
	private static double escapeScore(Kinematics.Escape e, boolean armed) {
		boolean defended = armed && e.ambush();
		if (e.survival() >= Kinematics.NEVER) {
			// A torpedo that runs dry just behind us is a gamble on its fuel.
			double narrow = Math.max(0, 130 - e.closest());
			return 400 + 0.3 * Math.min(500, e.closest()) - narrow * (defended ? 0.5 : 1.3);
		}
		// One hit leaves us crippled; the rocks or the border finish us.
		double wall = e.groundTime();
		// Leaving the arena loses even a won match, a torpedo hit only may.
		if (e.border())
			return e.hitTime() < wall ? e.hitTime() - 1.5 * Math.max(0, 60 - wall) : wall - 400;
		if (wall < Kinematics.NEVER)
			return wall - 12 - 60 * Geo.clamp((60 - wall) / 30, 0, 1);
		return e.hitTime() + (defended ? 150 : 0);
	}

	private double headingTo(Vec3 me, long tick, double x, double y) {
		// Whoever we are after cannot be outside, and we must not go near the edge.
		for (int i = 0; i < 20 && sea.boundary(x, y) < 350; i++) {
			x *= 0.96;
			y *= 0.96;
		}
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

	/** Keeps the chart of where the enemy may be up to date. */
	private void updateHunt(SubmarineInput in) {
		long tick = in.tick();
		if (target.secondsSincePing(tick) == 0)
			pingedAt = null;
		if (pingedAt != null && tick - lastPing > 10) {
			if (target.secondsSincePing(tick) > 30)
				hunt.silent(pingedAt.x(), pingedAt.y(), pingedAt.z(), tick / 50.0);
			pingedAt = null;
		}
		if (tick >= nextSpread) {
			nextSpread = tick + 750;
			if (target.ranged() && target.secondsSincePing(tick) < 45)
				hunt.seen(target.plane.x, target.plane.y, 250, tick / 50.0);
			else
				hunt.spread();
		}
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
			pingedAt = in.self().pose().position();
			threats.pinged(in.tick());
			lastPing = in.tick();
		}
	}

	// ── Weapons ──────────────────────────────────────────────────────

	/** How far off a torpedo may be by then if it steers a little differently from what we think. */
	private static double spread(ThreatBoard.Habit habit, ThreatBoard.Line line, Vec3 me, Vec3 g, double time) {
		double less = line.apart(habit.line().bend(habit.drive(), me.x(), me.y(), g.x(), g.y(), time, habit.share() - habit.sigma()), time);
		double more = line.apart(habit.line().bend(habit.drive(), me.x(), me.y(), g.x(), g.y(), time, habit.share() + habit.sigma()), time);
		// One of the two may already have run past us, which says nothing about the path before that.
		return Math.min(less, more);
	}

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
		double top = targetTop();
		if (target.distance(me) > (top < 12 ? 4300 : 3300))
			return;
		double margin = Kinematics.catchMargin(me.x(), me.y(), self.pose().heading(), Math.max(0, self.surgeSpeed()),
				target.plane.x, target.plane.y, target.plane.vx, target.plane.vy, 1.5, top);
		if (doomed ? margin > -250 : margin > sureShot() && lineOpen(me)) {
			if (!doomed)
				salvos++;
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
		// The pursuer's path can be told from any manoeuvre of ours, but from now on it has to be a straight one.
		if (tick - steadySince < STEADY || Math.abs(self.velocity().angular().z()) > 0.008 || !tubesClear(self))
			return false;
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		ThreatBoard.Track prey = null;
		ThreatBoard.Line course = null;
		double nearest = 1e9, hold = 0;
		long until = -1;
		// With torpedoes to spare even a doubtful shot beats being hit.
		double lax = self.torpedoesRemaining() > threats.enemy().size() + SPARE ? LAX : 1;
		for (var t : threats.enemy()) {
			if (tick <= t.screenedUntil || t.lastPing != tick)
				continue;
			// Whatever an earlier interceptor did to it, only echoes from after that count.
			long since = Math.max(Math.max(tick - 1500, t.born + 150), t.screenedUntil - 125);
			var habit = threats.habit(t, since, tick, me, g.x(), g.y(), threats.cruise(t));
			if (habit == null || habit.line().sigma() > 25 * lax)
				continue;
			var line = habit.line();
			Kinematics.Meeting m = null;
			for (int i = 0; i < 3; i++) {
				if (m != null)
					line = habit.line().bend(habit.drive(), me.x(), me.y(), g.x(), g.y(), m.time(), habit.share());
				m = Kinematics.meeting(me.x(), me.y(), g.x(), g.y(), self.pose().heading(), line.x(), line.y(), line.vx(),
						line.vy());
			}
			// Waiting makes the meeting more certain, but it also comes closer to us.
			double bent = spread(habit, line, me, g, m.time());
			double doubt = Math.hypot(Math.hypot(line.sigma(), 0.3 * m.time()), Math.hypot(bent, m.miss()));
			if (doubt > lax * (m.time() < 36 ? MISS_SOON : MISS_LATER))
				continue;
			if (m.miss() < 25 && m.gap() > 100 && m.time() < 48 && t.distance(me) < nearest
					&& clearRun(self, STRAIGHT * m.time() + 1)) {
				nearest = t.distance(me);
				prey = t;
				// Pursuers close the height difference in step with the range.
				double pass = depthIn(self, m.time())
						+ (line.z() - me.z()) * Math.min(1, m.gap() / Math.max(50, Math.hypot(line.x() - me.x(), line.y() - me.y())));
				course = line.reaching(pass, m.time());
				until = tick + (long) (m.time() * 50) + 150;
				hold = STRAIGHT * m.time();
			}
		}
		if (prey == null)
			return false;
		double pass = passingDepth(self, g);
		if (Double.isNaN(pass))
			return false;
		prey.screenedUntil = until;
		var m = new Mission(Mission.Kind.SCREEN, tick, course.x(), course.y(), course.z(), course.vx(), course.vy(),
				course.vz(), course.sigma(), me.x(), me.y(), me.z(), g.x(), g.y(), pass);
		out.launchTorpedo(new TorpedoLaunchCommand(self.pose().heading(), 0, config.minFuseRadius(), m.encode()));
		threats.ownLaunch(tick, me, self.pose().heading(), Math.max(0, self.surgeSpeed()), prey);
		lastShot = tick;
		holdUntil = Math.max(holdUntil, tick + (long) (50 * hold) + 25);
		holdHeading = self.pose().heading();
		holdSpeed = 15;
		holdDepth = ESCAPE_DEPTH;
		return true;
	}

	/**
	 * Depth at which an interceptor can let us overtake it without touching our hull, allowing for our
	 * own climbs and dives in the meantime; NaN if there is not enough water above and below.
	 */
	private double passingDepth(SubmarineState self, Vec3 ground) {
		Vec3 me = self.pose().position();
		double low = me.z(), high = me.z(), floor = -1e9;
		for (double t = 2; t <= 26; t += 4) {
			double z = depthIn(self, t);
			low = Math.min(low, z);
			high = Math.max(high, z);
		}
		for (double t = 2; t <= 26; t += 2)
			floor = Math.max(floor, sea.terrain.elevationAt(me.x() + ground.x() * t, me.y() + ground.y() * t));
		if (low - Kinematics.DIP - 16 > floor)
			return low - Kinematics.DIP;
		return high + Kinematics.DIP < -10 ? high + Kinematics.DIP : Double.NaN;
	}

	/** Is there room to run straight for a while, even if we are slightly off the intended heading? */
	private boolean clearRun(SubmarineState self, double seconds) {
		double h = self.pose().heading();
		return Kinematics.canHold(self, h, seconds, sea) && Kinematics.canHold(self, h - 0.04, seconds, sea)
				&& Kinematics.canHold(self, h + 0.04, seconds, sea);
	}

	/** Sends an interceptor to meet an oncoming torpedo while we hold our course. */
	private boolean meetFire(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		long tick = in.tick();
		if (tick >= standUntil || self.torpedoesRemaining() == 0 || tick - lastShot < 225
				|| in.activeSonarReturns().isEmpty() || !tubesClear(self))
			return false;
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		ThreatBoard.Track prey = null;
		ThreatBoard.Line course = null;
		Kinematics.Meeting when = null;
		var incoming = threats.enemy();
		int uncovered = 0;
		for (var t : incoming) {
			if (t.met == 0)
				uncovered++;
		}
		for (var t : incoming) {
			// Keep one for everyone before anyone gets a second.
			if (t.lastPing != tick || t.met > 1 || t.met == 1 && self.torpedoesRemaining() <= uncovered)
				continue;
			var habit = threats.habit(t, Math.max(tick - 1500, t.born + 150), tick, me, g.x(), g.y(), ThreatBoard.FRESH);
			if (habit == null)
				continue;
			var line = habit.line();
			Kinematics.Meeting m = null;
			for (int i = 0; i < 3; i++) {
				if (m != null)
					line = habit.line().bend(habit.drive(), me.x(), me.y(), g.x(), g.y(), m.time(), habit.share());
				m = Kinematics.encounter(me.x(), me.y(), g.x(), g.y(), self.pose().heading(), line.x(), line.y(), line.vx(),
						line.vy());
			}
			double bent = spread(habit, line, me, g, m.time());
			// Expected miss: what we do not know about its path, plus what the interceptor cannot make up for.
			double doubt = Math.hypot(Math.hypot(line.sigma(), 0.3 * m.time()), Math.hypot(bent, m.miss()));
			// Waiting for one more ping sharpens the picture, unless the chance is gone by then.
			var later = Kinematics.encounter(me.x() + 5 * g.x(), me.y() + 5 * g.y(), g.x(), g.y(), self.pose().heading(),
					line.x() + 5 * line.vx(), line.y() + 5 * line.vy(), line.vx(), line.vy());
			boolean last = later.miss() > 12 || later.gap() < 120;
			if (doubt > (last ? 55 : 36) || m.miss() > 25 || m.gap() < 110)
				continue;
			if (prey == null || t.met < prey.met || t.met == prey.met && t.distance(me) < prey.distance(me)) {
				prey = t;
				when = m;
				course = line;
			}
		}
		if (prey == null)
			return false;
		double far = Math.max(50, Geo.dist(course.x() - me.x(), course.y() - me.y()));
		double pass = depthIn(self, when.time()) + (course.z() - me.z()) * Math.min(1, when.gap() / far);
		course = course.reaching(pass, when.time());
		var m = new Mission(Mission.Kind.MEET, tick, course.x(), course.y(), course.z(), course.vx(), course.vy(),
				course.vz(), course.sigma(), me.x(), me.y(), me.z(), g.x(), g.y(), me.z());
		out.launchTorpedo(new TorpedoLaunchCommand(self.pose().heading(), 0, config.minFuseRadius(), m.encode()));
		threats.ownLaunch(tick, me, self.pose().heading(), Math.max(0, self.surgeSpeed()), prey);
		lastShot = tick;
		prey.met++;
		long over = tick + (long) (when.time() * 50) + 25;
		prey.screenedUntil = over + 125;
		holdHeading = self.pose().heading();
		holdSpeed = Geo.clamp(self.surgeSpeed(), 5, 15);
		holdUntil = Math.max(holdUntil, over);
		standUntil = Math.max(standUntil, over);
		return true;
	}

	private boolean lineOpen(Vec3 me) {
		double f = 1;
		// It may lie on a beach; the last bit is up to the torpedo.
		if (aground())
			f = Math.max(0.3, 1 - 220 / Math.max(1, target.distance(me)));
		return Geo.ridge(sea.terrain, me.x(), me.y(), me.x() + f * (target.plane.x - me.x()),
				me.y() + f * (target.plane.y - me.y()), 20) < -25;
	}

	/** It has not moved for minutes, so it is not likely to start now. */
	private boolean aground() {
		return target.secondsStill() > 100;
	}

	/** How fast the target can run from a torpedo. */
	private double targetTop() {
		return aground() ? 4 : crippled ? CRIPPLED_SPEED : 15;
	}

	/** One hit wrecks the engine; what the target does afterwards shows whether it really was one. */
	private void watchTarget(long tick) {
		if (hits > 0 && (tick - hitTick) / 50 > 25 && target.secondsSincePing(tick) == 0) {
			if (target.plane.speedOverGround() > 10.5 && target.sigma() < 120)
				tooFast++;
			crippled = tooFast < 4;
		}
	}

	private void launch(SubmarineInput in, SubmarineOutput out) {
		var self = in.self();
		Vec3 me = self.pose().position();
		Vec3 g = in.groundVelocity();
		var m = new Mission(Mission.Kind.HUNT, in.tick(), target.plane.x, target.plane.y, target.z(), target.plane.vx,
				target.plane.vy, 0, Geo.clamp(target.sigma(), 10, 600), me.x(), me.y(), me.z(), g.x(), g.y(), me.z());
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

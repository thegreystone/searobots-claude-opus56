package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.SonarContact;
import se.hirt.searobots.api.TerrainMap;
import se.hirt.searobots.api.TorpedoController;
import se.hirt.searobots.api.TorpedoInput;
import se.hirt.searobots.api.TorpedoLaunchContext;
import se.hirt.searobots.api.TorpedoOutput;
import se.hirt.searobots.api.Vec3;

/**
 * Homing torpedo. It pings once a second, keeps separate tracks of the target and of the launching
 * submarine (sonar cannot tell them apart), steers for the predicted collision point and hugs the
 * terrain only when it has to. If a pass misses the contact fuse, the warhead is fired by hand at
 * the closest point of approach.
 */
final class OpusTorpedo implements TorpedoController {

	/** How far we swing off course to spoil the aim of interceptors (radians). */
	static double JINK = 0.15;
	/** Seconds before impact at which that starts, and the fuel it takes to spare (s). */
	static double STEPS = 85, THRIFT = 10;
	private long nextStep;
	private int side;
	private static final double CRUISE = 22.8;
	private static final double SURFACE_LIMIT = -4.0;
	private static final double HALF_NOSE = 2.5;
	private static final double SAG = 7;
	private static final double TURN_PERSISTENCE = 20;
	private static final double TURN_RADIUS = 210;
	/** We do not try to pass over ground higher than this. */
	private static final double SHALLOWEST = -16;

	private final TorpedoPilot pilot = new TorpedoPilot();
	private final TurnFilter target = new TurnFilter();
	private final AxisFilter targetZ = new AxisFilter(0.15);
	private final PlanarFilter owner = new PlanarFilter(1.0);

	private TerrainMap terrain;
	private Mission mission;
	private long launchTick = -1;
	private long lastFixTick = -1;
	private int fixes;
	private double ownerZ;
	private double previousMiss = Double.MAX_VALUE;
	private double detour;
	private long nextDetour;
	private double ownerRange;
	private long ownerHeard = -1;

	@Override
	public void onLaunch(TorpedoLaunchContext context) {
		terrain = context.terrain();
		mission = Mission.decode(context.missionData());
		if (mission == null) {
			// No orders: assume a contact dead ahead.
			Vec3 p = context.launchPosition();
			double h = context.launchHeading();
			mission = new Mission(Mission.Kind.HUNT, 0, p.x() + 1500 * Math.sin(h), p.y() + 1500 * Math.cos(h), p.z(), 0,
					0, 0, 800, p.x(), p.y(), p.z(), 0, 0, p.z());
		}
		double s = Math.max(5, mission.sigma());
		target.init(mission.x(), mission.y(), mission.vx(), mission.vy(), s * s / 2, s * s / 2, 0, 9);
		targetZ.init(mission.z(), 0, 25, 1.0);
		owner.init(mission.ownX(), mission.ownY(), mission.ownVx(), mission.ownVy(), 25, 25, 0, 1);
		ownerZ = mission.ownZ();
	}

	@Override
	public void onTick(TorpedoInput input, TorpedoOutput output) {
		double dt = input.deltaTimeSeconds();
		if (launchTick < 0) {
			launchTick = input.tick();
			double age = mission.tick() > 0 ? Geo.clamp((launchTick - mission.tick()) * dt, 0, 60) : 0;
			target.predict(age);
			owner.predict(age);
		}
		target.predict(dt);
		targetZ.predict(dt);
		owner.predict(dt);

		output.setThrottle(1.0);
		if (mission.kind() != Mission.Kind.HUNT || (input.tick() - launchTick) * dt >= OpusSubmarine.SILENT)
			output.activeSonarPing();
		switch (mission.kind()) {
		case SCREEN -> {
			screen(input, output);
			return;
		}
		case MEET -> {
			meet(input, output);
			return;
		}
		case HUNT -> {
		}
		}
		absorbEchoes(input);
		hunt(input, output);
	}

	/**
	 * Interceptor. Torpedoes are invisible to torpedo sonar, so this one flies on arithmetic alone:
	 * a torpedo chasing a submarine on a steady course runs in a straight line, and the submarine
	 * has measured that line. Settle on it ahead of the pursuer, idle, and fire the warhead at the
	 * moment it draws level.
	 */
	private void screen(TorpedoInput input, TorpedoOutput output) {
		var pose = input.self();
		Vec3 me = pose.position();
		Vec3 ground = input.groundVelocity();
		double t = (input.tick() - mission.tick()) * input.deltaTimeSeconds();
		double ex = mission.x() + mission.vx() * t, ey = mission.y() + mission.vy() * t;
		double course = Math.atan2(mission.vx(), mission.vy());
		double dx = me.x() - ex, dy = me.y() - ey;
		double ahead = dx * Math.sin(course) + dy * Math.cos(course);
		double offset = dx * Math.cos(course) - dy * Math.sin(course);
		double sx = me.x() - mission.ownX() - mission.ownVx() * t, sy = me.y() - mission.ownY() - mission.ownVy() * t;
		double sub = Math.atan2(mission.ownVx(), mission.ownVy());
		double astern = -sx * Math.sin(sub) - sy * Math.cos(sub);
		double clear = clearance(input, Math.hypot(sx, sy));
		var order = Kinematics.ambush(astern, Math.abs(me.z() - mission.passZ()) < 8, course, offset);
		double heading = Geo.wrap(order.heading());
		// Depth they will have when they draw level with us.
		double pass = Math.max(0, ahead) / Math.max(5, Math.hypot(mission.vx(), mission.vy()) - input.speed());
		double ez = Math.min(-5, mission.z() + mission.vz() * (t + pass));
		if (astern < 46) {
			ez = mission.passZ();
		}
		// At this crawl it takes a steady nose-up just to hold depth.
		double pitch = Geo.clamp(Math.atan2(ez + SAG - me.z() - 5 * ground.z(), 35), -0.7, 0.7);
		pitch = Math.max(pitch, terrainPitch(me, pose.heading(), heading, 1000, Math.min(0, ground.z())));
		if (me.z() > SURFACE_LIMIT - 6)
			pitch = Math.min(pitch, (SURFACE_LIMIT - me.z()) * 0.05);
		pilot.steer(pose, input.velocity(), input.speed(), heading, pitch, 0, output);
		output.setThrottle(Kinematics.torpedoThrottle(order.speed(), input.speed()));
		output.publishTarget(ex, ey, ez);
		// Both charges sit in the nose, so compare nose with nose.
		double lead = HALF_NOSE * (Math.cos(Geo.turn(course, pose.heading())) - 1);
		if (input.tick() - launchTick > 125 && ahead + lead < 0.3 && clear > 88)
			output.detonate();
	}

	/**
	 * Interceptor for a torpedo that is still coming towards us: fly to the point where the two paths
	 * cross and fire at the moment they are closest. Works as long as our submarine holds its course,
	 * because then the attacker holds its own.
	 */
	private void meet(TorpedoInput input, TorpedoOutput output) {
		var pose = input.self();
		Vec3 me = pose.position();
		Vec3 ground = input.groundVelocity();
		double t = (input.tick() - mission.tick()) * input.deltaTimeSeconds();
		double vx = mission.vx(), vy = mission.vy(), v = Geo.dist(vx, vy);
		// Nose to nose, that is where the charges are.
		double dx = mission.x() + vx * t + HALF_NOSE * vx / v - me.x() - HALF_NOSE * Math.sin(pose.heading());
		double dy = mission.y() + vy * t + HALF_NOSE * vy / v - me.y() - HALF_NOSE * Math.cos(pose.heading());
		double wait = Kinematics.meetTime(dx, dy, vx, vy);
		double heading = Math.atan2(dx + vx * wait, dy + vy * wait);
		double wx = vx - ground.x(), wy = vy - ground.y();
		double left = -(dx * wx + dy * wy) / Math.max(1, wx * wx + wy * wy);
		double ez = Math.min(-5, mission.z() + mission.vz() * (t + Math.max(0, left)));
		double flat = Math.max(35, 0.6 * input.speed() * Math.max(0, left));
		double pitch = Geo.clamp(Math.atan2(ez - me.z() - 3 * ground.z(), flat), -0.6, 0.6);
		pitch = Math.max(pitch, terrainPitch(me, pose.heading(), heading, 1000, Math.min(0, ground.z())));
		if (me.z() > SURFACE_LIMIT - 6)
			pitch = Math.min(pitch, (SURFACE_LIMIT - me.z()) * 0.05);
		pilot.steer(pose, input.velocity(), input.speed(), heading, pitch, 0, output);
		output.publishTarget(me.x() + dx, me.y() + dy, ez);
		double sx = me.x() - mission.ownX() - mission.ownVx() * t, sy = me.y() - mission.ownY() - mission.ownVy() * t;
		double clear = clearance(input, Geo.dist(sx, sy));
		if (input.tick() - launchTick > 125 && left < 0.01 && clear > 88)
			output.detonate();
	}

	/**
	 * An interceptor lies in wait where our path would have taken us, had we kept to it. So on the
	 * last stretch we step to one side or the other every now and then, at no great cost in speed.
	 */
	private double sidestep(TorpedoInput input, Vec3 me, double left) {
		long tick = input.tick();
		if (left > STEPS || input.fuelRemaining() < left + THRIFT)
			return 0;
		if (tick >= nextStep) {
			// Nothing else in here depends on chance; where we are to the millimetre will do.
			long dice = Double.doubleToLongBits(me.x() * 31 + me.y()) * 0x9E3779B97F4A7C15L;
			side = side == 0 ? (dice >>> 63 == 0 ? 1 : -1) : -side;
			nextStep = tick + 350 + (dice >>> 33) % 500;
		}
		return JINK * side * Geo.clamp((left - 10) / 6, 0, 1);
	}

	/**
	 * Distance to the nearest submarine we must not blow up along with the pursuer: measured if we
	 * have heard one lately, otherwise reckoned from its course at launch.
	 */
	private double clearance(TorpedoInput input, double reckoned) {
		double near = Double.MAX_VALUE;
		for (SonarContact c : input.activeSonarReturns()) {
			if (c.classification() != SonarContact.Classification.TORPEDO && c.range() > 0)
				near = Math.min(near, c.range());
		}
		if (near < Double.MAX_VALUE) {
			ownerRange = near;
			ownerHeard = input.tick();
		}
		return ownerHeard >= 0 && input.tick() - ownerHeard < 150 ? ownerRange : reckoned;
	}

	private void absorbEchoes(TorpedoInput input) {
		Vec3 me = input.self().position();
		for (SonarContact c : input.activeSonarReturns()) {
			if (c.classification() == SonarContact.Classification.TORPEDO || !(c.range() > 0))
				continue;
			double z = Double.isFinite(c.estimatedDepth()) ? c.estimatedDepth() : target(me);
			double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(z - me.z())));
			double x = me.x() + flat * Math.sin(c.bearing());
			double y = me.y() + flat * Math.cos(c.bearing());
			double sigmaR = Math.max(1.0, c.range() * 0.02);
			double sigmaC = Math.max(0.5, flat * Math.max(c.bearingUncertainty(), 0.005));
			double toOwner = owner.mahalanobis2(x, y, c.bearing(), sigmaR, sigmaC)
					+ Geo.sq((z - ownerZ) / (15 + 0.02 * c.range()));
			double toTarget = target.mahalanobis2(x, y, c.bearing(), sigmaR, sigmaC)
					+ Geo.sq((z - targetZ.pos) / (targetZ.sigma() + 5 + 0.02 * c.range()));
			if (toOwner < 25 && toOwner < toTarget) {
				owner.fix(x, y, c.bearing(), sigmaR, sigmaC);
				owner.limitSpeed(16);
				ownerZ += 0.4 * (z - ownerZ);
				continue;
			}
			if (fixes < 3 || toTarget < 60 || input.tick() - lastFixTick > 400) {
				if (toTarget > 200) {
					target.initPolar(x, y, 0, 0, c.bearing(), sigmaR, sigmaC, 6);
					targetZ.init(z, 0, 0.02 * c.range() + 0.5, 1.0);
				}
				target.fix(x, y, c.bearing(), sigmaR, sigmaC);
				target.limitSpeed(16.5);
				targetZ.update(z, Math.max(0.6, 0.02 * c.range()));
				targetZ.rate = Geo.clamp(targetZ.rate, -5, 5);
				fixes++;
				lastFixTick = input.tick();
			}
		}
	}

	private double target(Vec3 me) {
		return Double.isFinite(targetZ.pos) ? targetZ.pos : me.z();
	}

	private void hunt(TorpedoInput input, TorpedoOutput output) {
		var pose = input.self();
		Vec3 me = pose.position();
		Vec3 ground = input.groundVelocity();
		Vec3 water = input.velocity().linear();
		double driftX = ground.x() - water.x(), driftY = ground.y() - water.y();

		// Collision point: the target moves on while we cover the remaining distance.
		double tx = target.x, ty = target.y, tz = Math.min(targetZ.pos, -3);
		double v = Math.max(input.speed(), CRUISE - 2);
		double t = 0;
		double[] moved = {0, 0};
		for (int i = 0; i < 6; i++) {
			moved = target.ahead(t, TURN_PERSISTENCE * Math.min(1, 12 / Math.max(t, 1)));
			double ax = tx + moved[0] - driftX * t - me.x();
			double ay = ty + moved[1] - driftY * t - me.y();
			double az = tz + targetZ.rate * Math.min(t, 5) - me.z();
			t = Math.min(200, Math.sqrt(ax * ax + ay * ay + az * az) / v);
		}
		double aimX = tx + moved[0] - driftX * t;
		double aimY = ty + moved[1] - driftY * t;
		double aimZ = Math.min(tz + targetZ.rate * Math.min(t, 5), -3);
		output.publishTarget(aimX, aimY, aimZ);

		double flat = Math.hypot(aimX - me.x(), aimY - me.y());
		double heading = Geo.bearing(me.x(), me.y(), aimX, aimY);
		if (input.tick() >= nextDetour) {
			nextDetour = input.tick() + 10;
			detour = detour(me, pose.heading(), Math.tan(Geo.clamp(pose.pitch(), -0.7, 0.7)), heading, flat);
		}
		heading = Geo.wrap(heading + detour + sidestep(input, me, t));
		double sink = ground.z() - input.speed() * Math.sin(pose.pitch());
		double pitch = Math.atan2(aimZ - me.z() - sink * Math.min(t, 20), Math.max(flat, 5));
		pitch = Geo.clamp(pitch, -0.8, 0.8);
		pitch = Math.max(pitch, terrainPitch(me, pose.heading(), heading, flat, Math.min(0, ground.z())));
		if (me.z() > SURFACE_LIMIT - 6)
			pitch = Math.min(pitch, (SURFACE_LIMIT - me.z()) * 0.05);

		double calm = Geo.clamp((t - 8) / 20, 0, 1) * Geo.clamp(1.2 - 3 * Math.abs(Geo.turn(pose.heading(), heading)), 0, 1);
		pilot.steer(pose, input.velocity(), input.speed(), heading, pitch, calm, output);
		fireAtClosestApproach(input, output, me, ground);
	}

	/** Pitch needed to clear the ground ahead, both where we point and where we are turning to. */
	private double terrainPitch(Vec3 me, double nose, double wanted, double flat, double sinking) {
		double need = -1;
		double reach = Math.min(420, Math.max(60, flat));
		for (double s = 6; s <= reach; s += 12) {
			double h = nose + Geo.turn(nose, wanted) * Math.min(1, s / 200);
			double floor = terrain.elevationAt(me.x() + Math.sin(h) * s, me.y() + Math.cos(h) * s);
			// A target sitting near the bottom must still be reachable.
			double clear = s > flat - 80 ? 4 : 13;
			double rise = floor + clear - me.z() - sinking * Math.min(2.5, s / 20);
			if (rise > -s) {
				need = Math.max(need, Math.atan2(rise, Math.max(4, s - 18)));
			}
		}
		return Math.min(need, 0.95);
	}

	/** Smallest change of heading that leads past islands and slopes too steep to climb. */
	private double detour(Vec3 me, double nose, double slope, double wanted, double flat) {
		double reach = Math.min(flat - 40, 750);
		if (reach < 60)
			return 0;
		double best = Double.MAX_VALUE, choice = 0;
		for (int k = 0; k < 25; k++) {
			double offset = (k % 2 == 0 ? 1 : -1) * ((k + 1) / 2) * 0.16;
			double open = openWater(me, nose, slope, wanted + offset, reach);
			double cost = Math.abs(offset) + 0.3 * Math.abs(offset - detour) + (open < reach ? 3 + 4 * (1 - open / reach) : 0);
			if (cost < best) {
				best = cost;
				choice = offset;
			}
			if (k == 0 && open >= reach && Math.abs(detour) < 0.2)
				return 0;
		}
		return choice;
	}

	/** How far we get on a heading, turn included, before the ground is higher than we can climb. */
	private double openWater(Vec3 me, double nose, double slope, double heading, double reach) {
		double x = me.x(), y = me.y(), h = nose;
		for (double s = 15; s <= reach; s += 15) {
			h += Geo.clamp(Geo.turn(h, heading), -15 / TURN_RADIUS, 15 / TURN_RADIUS);
			x += 15 * Math.sin(h);
			y += 15 * Math.cos(h);
			double floor = terrain.elevationAt(x, y);
			if (floor > SHALLOWEST || floor + 9 > me.z() + Math.min(0.65 * s, slope * s + 0.0009 * s * s))
				return s;
		}
		return reach;
	}

	private void fireAtClosestApproach(TorpedoInput input, TorpedoOutput output, Vec3 me, Vec3 ground) {
		if (fixes == 0 || input.tick() - launchTick < 250)
			return;
		double miss = hullDistance(me, input.self().heading(), input.self().pitch(), 0, ground);
		// A wide pass is worth another try as long as there is fuel to come around.
		double worth = (input.tick() - launchTick) / 50.0 < 190 ? 16 : 34;
		if (miss < worth && ownerDistance(me) > 90) {
			double soon = hullDistance(me, input.self().heading(), input.self().pitch(), 0.1, ground);
			if (soon > miss && miss >= previousMiss - 0.05 && miss > 4.5) {
				output.detonate();
			}
		}
		previousMiss = miss;
	}

	private double ownerDistance(Vec3 me) {
		return Math.hypot(Math.hypot(owner.x - me.x(), owner.y - me.y()), ownerZ - me.z());
	}

	/** Estimated distance from our nose to the target's hull a moment from now. */
	private double hullDistance(Vec3 me, double heading, double pitch, double ahead, Vec3 ground) {
		double nx = me.x() + ground.x() * ahead + Math.sin(heading) * Math.cos(pitch) * HALF_NOSE;
		double ny = me.y() + ground.y() * ahead + Math.cos(heading) * Math.cos(pitch) * HALF_NOSE;
		double nz = me.z() + ground.z() * ahead + Math.sin(pitch) * HALF_NOSE;
		double dx = nx - (target.x + target.vx * ahead);
		double dy = ny - (target.y + target.vy * ahead);
		double dz = nz - (targetZ.pos + targetZ.rate * ahead);
		double v = target.speedOverGround();
		double along = 0;
		if (v > 1.5) {
			double ux = target.vx / v, uy = target.vy / v;
			along = Geo.clamp(dx * ux + dy * uy, -33, 33);
			dx -= along * ux;
			dy -= along * uy;
		}
		return Math.max(0, Math.sqrt(dx * dx + dy * dy + dz * dz) - 5);
	}

}

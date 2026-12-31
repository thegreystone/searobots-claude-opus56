package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** How well does the submarine survive incoming torpedoes when it cannot shoot back? */
public final class Dodge {

	record Out(int hp, double closest, int hits) {
	}

	/** Keeps the real controller but tells it the racks are empty, or keeps it deaf until -Dwait ticks have passed. */
	static final class Unarmed implements SubmarineController {
		private final SubmarineController inner;
		private final boolean armed = !Boolean.getBoolean("unarmed");

		Unarmed(SubmarineController inner) {
			this.inner = inner;
		}

		@Override
		public TorpedoController createTorpedoController() {
			return inner.createTorpedoController();
		}

		private static boolean deaf(SubmarineInput in) {
			return Boolean.getBoolean("surprise") && in.tick() < Integer.getInteger("wait", 0);
		}

		@Override
		public void onMatchStart(MatchContext c) {
			inner.onMatchStart(c);
		}

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			inner.onTick(new SubmarineInput() {
				public long tick() {
					return in.tick();
				}

				public double deltaTimeSeconds() {
					return in.deltaTimeSeconds();
				}

				public SubmarineState self() {
					var s = in.self();
					return new SubmarineState(s.pose(), s.velocity(), s.surgeSpeed(), s.hp(), armed ? s.torpedoesRemaining() : 0);
				}

				public EnvironmentSnapshot environment() {
					return in.environment();
				}

				public List<SonarContact> sonarContacts() {
					return deaf(in) ? List.of() : in.sonarContacts();
				}

				public List<SonarContact> activeSonarReturns() {
					return deaf(in) ? List.of() : in.activeSonarReturns();
				}

				public int activeSonarCooldownTicks() {
					return in.activeSonarCooldownTicks();
				}

				public List<ExplosionEvent> explosionEvents() {
					return in.explosionEvents();
				}
			}, out);
		}
	}

	/** Pings, shoots a salvo when told to, then sits still. */
	static final class Gunner implements SubmarineController {
		final String torp;
		final int salvo, spacing;
		final double fuse;
		int fired;
		long last = -10000;
		double heading = Double.NaN;

		Gunner(String torp, int salvo, int spacing, double fuse) {
			this.torp = torp;
			this.salvo = salvo;
			this.spacing = spacing;
			this.fuse = fuse;
		}

		@Override
		public TorpedoController createTorpedoController() {
			return switch (torp) {
			case "opus" -> new OpusTorpedo();
			case "lead" -> new RivalTorpedo(true, true);
			case "fast" -> new RivalTorpedo(true, false);
			default -> new RivalTorpedo(false, true);
			};
		}

		@Override
		public void onTick(SubmarineInput in, SubmarineOutput out) {
			var p = in.self().pose().position();
			if (Double.isNaN(heading))
				heading = in.self().pose().heading();
			Helm.steer(in.self(), heading, p.z(), 0.02, true, true, out);
			if (in.tick() % 250 == 200 && in.tick() >= Integer.getInteger("wait", 0))
				out.activeSonarPing();
			for (var c : in.activeSonarReturns()) {
				if (in.tick() < Integer.getInteger("wait", 0) || fired >= salvo || c.classification() == SonarContact.Classification.TORPEDO || in.tick() - last < spacing)
					continue;
				double flat = Math.sqrt(Math.max(1, c.range() * c.range() - Geo.sq(c.estimatedDepth() - p.z())));
				var m = new Mission(Mission.Kind.HUNT, in.tick(), p.x() + flat * Math.sin(c.bearing()),
						p.y() + flat * Math.cos(c.bearing()), c.estimatedDepth(), 0, 0, 0, c.range() * 0.03, p.x(), p.y(), p.z(), 0, 0, p.z());
				out.launchTorpedo(new TorpedoLaunchCommand(c.bearing(), 0, fuse, m.encode()));
				fired++;
				last = in.tick();
			}
		}
	}

	/** Interceptors launched, and how many went off close enough to a torpedo to destroy it. */
	private static final java.util.concurrent.atomic.AtomicInteger SHOTS = new java.util.concurrent.atomic.AtomicInteger(), KILLS = new java.util.concurrent.atomic.AtomicInteger(),
			LEFT = new java.util.concurrent.atomic.AtomicInteger();

	/** Real submarine that may shoot at torpedoes but not at the gunner; or, with -Dunarmed=true, not at all. */
	static SubmarineController last;

	static SubmarineController defender() {
		var sub = new OpusSubmarine();
		sub.holdFire = true;
		last = sub;
		return Boolean.getBoolean("unarmed") || Boolean.getBoolean("surprise") ? new Unarmed(sub) : sub;
	}

	static Out run(String torp, int salvo, double fuse, double range, double aspect, long seed, boolean trace, PrintStream real) {
		var base = GeneratedWorld.flatOcean(-600, -150);
		var cfg = new MatchConfig(seed, 50, 50 * 420, 2, 8, 1000, 50, 5, 30, -400, -700, base.config().battleArea(), 1500, 10,
				-30, -1000, 15, base.config().startTime());
		var world = new GeneratedWorld(cfg, base.terrain(), List.of(), new CurrentField(List.of()),
				List.of(new Vec3(0, -500, -150), new Vec3(0, range - 500, -170)));
		if (Boolean.getBoolean("terrain")) {
			var place = place(seed, range);
			world = place.world;
			aspect = place.heading;
		}
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		double[] best = {1e9};
		// -Dlist=true: tell what happened in every trial we did not survive.
		StringBuilder story = Boolean.getBoolean("list") ? new StringBuilder() : null;
		int[] st = {1000, 0};
		sim.run(world, List.of(new Gunner(torp, salvo, 250, fuse), defender()),
				List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), List.of(0.0, aspect), new SimulationListener() {
					String seen = "", lastWord = "";
					final Set<Integer> known = new HashSet<>(), fired = new HashSet<>();

					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torps) {
						var me = subs.get(1);
						for (var t : torps)
							if (t.ownerId() == 0)
								best[0] = Math.min(best[0], HullGeometry.bowDistanceToHull(t, me));
						if (story != null) {
							String word = me.status().split(" ")[0];
							if (!word.equals(lastWord)) {
								story.append(String.format(Locale.ROOT, " %.0f:%s", tick / 50.0, me.status()));
								lastWord = word;
							}
							for (var t : torps)
								if (t.ownerId() == 1 && known.add(t.id()))
									story.append(String.format(Locale.ROOT, " %.0f:*SHOT*", tick / 50.0));
							if (me.hp() < st[0]) {
								double near = 1e9;
								for (var t : torps)
									if (t.ownerId() == 0)
										near = Math.min(near, HullGeometry.bowDistanceToHull(t, me));
								story.append(String.format(Locale.ROOT, " %.0f:HIT-%d%s", tick / 50.0, st[0] - me.hp(), near > 60 ? "(ground)" : ""));
							}
						}
						if (me.hp() < st[0]) {
							st[1]++;
							if (trace)
								real.printf("  HIT -%d%n", st[0] - me.hp());
							st[0] = me.hp();
						}
						if (trace && tick % 250 == 0) {
							var p = me.pose().position();
							real.printf("%5.0f (%.0f,%.0f,%.0f) h%.0f v%.1f %s", tick / 50.0, p.x(), p.y(), p.z(),
									Math.toDegrees(me.pose().heading()), me.speed(), me.status());
							for (var t : torps)
								real.printf(" | %s%d (%.0f,%.0f) d%.0f v%.0f z%.0f", t.ownerId() == 1 ? "own" : "", t.id() - 1000, t.pose().position().x(), t.pose().position().y(), HullGeometry.bowDistanceToHull(t, me), t.speed(),
										t.pose().position().z());
							real.println();
						}
						for (var t : torps) {
							if (t.ownerId() == 1 && fired.add(t.id()))
								SHOTS.incrementAndGet();
							if (!t.alive() && t.ownerId() == 1) {
								double gap = 1e9;
								for (var o : torps)
									if (o.ownerId() == 0)
										gap = Math.min(gap, o.pose().position().distanceTo(t.pose().position()));
								if (gap < 27)
									KILLS.incrementAndGet();
							}
						}
						if (trace) {
							for (var t : torps) {
								if (!t.alive() && t.ownerId() == 1) {
									real.printf("%5.1f own %d gone at (%.0f,%.0f,%.0f):", tick / 50.0, t.id() - 1000, t.pose().position().x(), t.pose().position().y(), t.pose().position().z());
									for (var o : torps)
										if (o.ownerId() == 0) {
											var q = o.pose().position();
											double al = (q.x() - t.pose().position().x()) * Math.sin(o.pose().heading()) + (q.y() - t.pose().position().y()) * Math.cos(o.pose().heading());
											real.printf("  %d at %.0f m (along %.0f, dz %.0f)", o.id() - 1000, q.distanceTo(t.pose().position()), al, q.z() - t.pose().position().z());
										}
									real.println();
								}
							}
						}
						// Leaving the arena is as good as dead.
						var spot = me.pose().position();
						if (Boolean.getBoolean("terrain") && Math.hypot(spot.x(), spot.y()) > 6990) {
							st[0] = 0;
							LEFT.incrementAndGet();
							sim.stop();
							return;
						}
						if (st[0] <= 0 || (tick > 3000 && torps.isEmpty()))
							sim.stop();
					}

					@Override
					public void onMatchEnd() {
					}
				});
		if (story != null && st[0] <= 0)
			synchronized (real) {
				real.printf("DEAD %s %.0f %d%s%n", torp, range, seed, story);
			}
		return new Out(st[0], best[0], st[1]);
	}

	private record Place(GeneratedWorld world, double heading) {
	}

	/** Real terrain (-Dterrain=true): a random spot with a gunner at the given range who has a clear line to us. */
	private static Place place(long seed, double range) {
		var rng = new Random(seed * 7919 + (long) range);
		String[] files = new File(System.getProperty("worlds", "target/worlds")).list((d, n) -> n.endsWith(".bin"));
		Arrays.sort(files);
		while (true) {
			String f = files[rng.nextInt(files.length)];
			var cfg = MatchConfig.withDefaults(Long.parseUnsignedLong(f.substring(0, f.length() - 4), 16)).withMatchDurationTicks(50 * 420);
			var w = Worlds.get(cfg);
			for (int i = 0; i < 40; i++) {
				// -Dedge=true: close to the border
				double r = Boolean.getBoolean("edge") ? 5700 + 900 * rng.nextDouble() : 6300 * Math.sqrt(rng.nextDouble()), a = rng.nextDouble() * 2 * Math.PI, b = rng.nextDouble() * 2 * Math.PI;
				double x = r * Math.sin(a), y = r * Math.cos(a), gx = x + range * Math.sin(b), gy = y + range * Math.cos(b);
				if (Math.hypot(gx, gy) > 6500)
					continue;
				boolean open = true;
				for (double d = -200; d <= range + 200 && open; d += 25)
					open = w.terrain().elevationAt(x + d * Math.sin(b), y + d * Math.cos(b)) < -190;
				if (open)
					return new Place(new GeneratedWorld(cfg, w.terrain(), w.thermalLayers(), w.currentField(),
							List.of(new Vec3(gx, gy, -140), new Vec3(x, y, -150))), rng.nextDouble() * 2 * Math.PI);
			}
		}
	}

	/** Defender's heading; the gunner is due south. With -Daspect=N it faces the gunner give or take N degrees. */
	private static double aspect(Random rng) {
		// -Dfixed=N: the gunner is N degrees off the bow, on either side, give or take 8.
		Integer fixed = Integer.getInteger("fixed");
		if (fixed != null)
			return Math.PI + (rng.nextBoolean() ? 1 : -1) * Math.toRadians(fixed + 16 * rng.nextDouble() - 8);
		int around = Integer.getInteger("aspect", 180);
		return Math.PI + Math.toRadians(around) * (2 * rng.nextDouble() - 1);
	}

	public static void main(String[] a) throws Exception {
		// -Dset=FIELD=value,...: tweak tunables of the submarine
		for (String kv : System.getProperty("set", "").split(",")) {
			if (kv.isEmpty())
				continue;
			var f = OpusSubmarine.class.getDeclaredField(kv.substring(0, kv.indexOf('=')));
			f.setAccessible(true);
			f.setDouble(null, Double.parseDouble(kv.substring(kv.indexOf('=') + 1)));
		}
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		if (a.length > 3) {
			var rng = new Random(Long.parseLong(a[3]) * 0x9E3779B97F4A7C15L);
			real.println(run(a[0], Integer.parseInt(a[1]), 12, Double.parseDouble(a[2]), aspect(rng), Long.parseLong(a[3]), true, real));
			return;
		}
		int n = Integer.parseInt(a[0]);
		int salvo = Integer.parseInt(a[1]);
		var pool = Executors.newFixedThreadPool(16);
		double[] ranges = Arrays.stream(System.getProperty("ranges", "800,1200,1600,2000,2500,3000").split(","))
				.mapToDouble(Double::parseDouble).toArray();
		for (String torp : a.length > 2 ? a[2].split(",") : new String[] {"opus", "lead", "fast", "pure"}) {
			real.printf("%-5s salvo %d untouched%%/alive%% :", torp, salvo);
			for (double r : ranges) {
				SHOTS.set(0);
				KILLS.set(0);
				LEFT.set(0);
				var fs = new ArrayList<Future<Out>>();
				for (int i = 0; i < n; i++) {
					long seed = 300 + i;
					// Neighbouring seeds make Random start with nearly the same number.
					double aspect = aspect(new Random(seed * 0x9E3779B97F4A7C15L));
					fs.add(pool.submit(() -> run(torp, salvo, torp.equals("opus") ? 5 : 12, r, aspect, seed, false, real)));
				}
				int clean = 0, alive = 0;
				for (var f : fs) {
					var o = f.get();
					if (o.hp == 1000)
						clean++;
					if (o.hp > 0)
						alive++;
				}
				real.printf("  %4.0fm %3d/%3d (%.1f shots, %d%% kill, %d left)", r, 100 * clean / n, 100 * alive / n, SHOTS.get() / (double) n,
						100 * KILLS.get() / Math.max(1, SHOTS.get()), LEFT.get());
			}
			real.println();
		}
		pool.shutdown();
	}
}

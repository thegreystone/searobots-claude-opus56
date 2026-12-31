package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/**
 * Headless match runner for development. Records physical events only: positions, launches,
 * detonations, damage and submarine status text. It never touches an opponent's torpedo orders,
 * contact estimates or guidance diagnostics.
 */
public final class Arena {

	static final class Torp {
		int id, owner;
		long born;
		double range, aspect, offBow, closest = 1e9, ownSpeed, tgtSpeed, damage, fuel, lastX, lastY, lastZ;
		String fate = "?";
		/** Seconds the ground hid the target from it: in total, and the longest spell. */
		int blind, spell, longest;
		long died;
	}

	record Result(int game, long seed, boolean swapped, String outcome, String reason, double secs, int hpA, int hpB,
			int firedA, int firedB, long cpuA, List<Torp> torps, String log, String forfeit) {
	}

	static Supplier<SubmarineController> factory(String spec) {
		String cls = spec.contains(":") ? spec.substring(0, spec.indexOf(':')) : spec;
		String arg = spec.contains(":") ? spec.substring(spec.indexOf(':') + 1) : null;
		if (cls.equals("pool"))
			return pool(arg);
		if (cls.equals("self"))
			cls = "se.hirt.searobots.sub.opus56.OpusSubmarine";
		if (!cls.contains(".") && Set.of("claude", "codex", "gemini", "default").contains(cls)) {
			var r = ControllerLoader.resolve(cls);
			return () -> r.factory().get();
		}
		final String name = cls.contains(".") ? cls : "se.hirt.searobots.sub.opus56." + cls;
		return () -> {
			try {
				var c = Class.forName(name);
				if (arg != null) {
					var k = c.getDeclaredConstructor(String.class);
					k.setAccessible(true);
					return (SubmarineController) k.newInstance(arg);
				}
				var k = c.getDeclaredConstructor();
				k.setAccessible(true);
				return (SubmarineController) k.newInstance();
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		};
	}

	/** An opponent from the league's sparring pool, loaded from its published jar; -Dpool points at the pool folder. */
	private static Supplier<SubmarineController> pool(String slug) {
		try {
			Path dir = Path.of(System.getProperty("pool"));
			String all = Files.readString(dir.resolve("pool.json"));
			String entry = all.substring(all.indexOf("\"slug\" : \"" + slug + "\""));
			String cls = entry.replaceFirst("(?s).*?\"controllerClass\" : \"([^\"]+)\".*", "$1");
			String jar = entry.replaceFirst("(?s).*?\"jarFile\" : \"([^\"]+)\".*", "$1");
			// Older versions of ourselves share our package: the jar comes first.
			var loader = new java.net.URLClassLoader(new java.net.URL[] {dir.resolve(jar).toUri().toURL()}, Arena.class.getClassLoader()) {
				@Override
				protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
					synchronized (getClassLoadingLock(name)) {
						if (name.startsWith("se.hirt.searobots.sub.") && findLoadedClass(name) == null && findResource(name.replace('.', '/') + ".class") != null)
							return findClass(name);
					}
					return super.loadClass(name, resolve);
				}
			};
			var c = Class.forName(cls, true, loader).getDeclaredConstructor();
			if (c.getDeclaringClass().getClassLoader() != loader)
				throw new IllegalStateException("not from " + jar);
			return () -> {
				try {
					return (SubmarineController) c.newInstance();
				} catch (ReflectiveOperationException e) {
					throw new IllegalStateException(e);
				}
			};
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	/** Samples of "true launches, our count", once a minute. */
	private static final boolean COUNT = Boolean.getBoolean("count");
	private static final java.util.Set<Object> SEEN = java.util.concurrent.ConcurrentHashMap.newKeySet();
	static final java.util.concurrent.ConcurrentSkipListMap<String, Integer> COUNTS = new java.util.concurrent.ConcurrentSkipListMap<>();

	static Result play(Supplier<SubmarineController> fa, Supplier<SubmarineController> fb, int game, long seed,
			int minutes, double traceEvery) {
		boolean swap = game % 2 == 0;
		int ia = swap ? 1 : 0, ib = 1 - ia;
		var cfg = MatchConfig.withDefaults(seed).withMatchDurationTicks(minutes * 60 * 50);
		var world = Worlds.get(cfg);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		if (!Boolean.getBoolean("fast"))
			sim.setControllerLimits(SimulationLoop.ControllerLimits.leagueDefaults());
		var a = fa.get();
		var b = fb.get();
		var log = new StringBuilder();
		var torps = new LinkedHashMap<Integer, Torp>();
		int[] hp = {1000, 1000};
		String[] status = {"", ""};
		int step = traceEvery > 0 ? Math.max(1, (int) (traceEvery * 50)) : 0;
		sim.run(world, swap ? List.of(b, a) : List.of(a, b),
				List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> live) {
						if (COUNT && a instanceof OpusSubmarine o) {
							for (var t : live) {
								if (torps.get(t.id()) == null) continue; long age = (tick - torps.get(t.id()).born) / 50;
								if (tick % 50 == 0 && t.alive() && age >= 225)
									COUNTS.merge(String.format("HULK %d fuel%s v%d z%d", Math.min(age / 15 * 15, 600), t.fuelRemaining() > 0 ? "+" : "0", Math.round(t.speed() / 3) * 3, Math.round(t.pose().position().z() / 150) * 150), 1, Integer::sum);
							}
							for (var k : o.threats.enemy()) {
								if (tick - k.born > 3000 || !SEEN.add(k))
									continue;
								// What is it that we just took for a new enemy torpedo?
								String what = "nothing";
								double near = 600;
								TorpedoSnapshot who = null;
								for (var t : live) {
									double d = Math.hypot(t.pose().position().x() - k.plane.x, t.pose().position().y() - k.plane.y);
									if (d < near && t.alive()) {
										near = d;
										who = t;
									}
								}
								if (who != null) {
									long age = (tick - torps.get(who.id()).born) / 50;
									what = (who.ownerId() == ia ? "own" : "enemy") + (SEEN.add(game + "/" + seed + "/" + ib + "#" + who.id()) ? " first" : " again")
											+ (age < 30 ? " <30s" : age < 120 ? " <120s" : age < 235 ? " <235s" : " spent") + " v" + Math.round(who.speed() / 5) * 5;
								}
								COUNTS.merge("NEW " + (k.pings > 0 ? "echo " : "heard ") + what + " d<" + (near >= 600 ? "-" : (int) Math.ceil(near / 150) * 150), 1, Integer::sum);
							}
						}
						if (tick % 3000 == 2999 && a instanceof OpusSubmarine o && COUNT) {
							int truth = (int) torps.values().stream().filter(t -> t.owner == 1).count();
							COUNTS.merge(truth + " heard " + o.threats.enemyLaunches(), 1, Integer::sum);
							COUNTS.merge(truth + " sure " + o.threats.confirmed(), 1, Integer::sum);
						}
						for (var t : live) {
							var me = subs.get(t.ownerId());
							var foe = subs.get(1 - t.ownerId());
							var tp = t.pose().position();
							var rec = torps.get(t.id());
							if (rec == null) {
								rec = new Torp();
								rec.id = t.id();
								rec.owner = t.ownerId() == ia ? 0 : 1;
								rec.born = tick;
								rec.range = me.pose().position().distanceTo(foe.pose().position());
								double brg = Geo.bearing(foe.pose().position().x(), foe.pose().position().y(),
										me.pose().position().x(), me.pose().position().y());
								rec.aspect = Math.toDegrees(Math.abs(Geo.turn(foe.pose().heading(), brg)));
								rec.offBow = Math.toDegrees(Math.abs(Geo.turn(me.pose().heading(), Geo.wrap(brg + Math.PI))));
								rec.ownSpeed = me.speed();
								rec.tgtSpeed = foe.speed();
								torps.put(t.id(), rec);
								if (step > 0)
									log.append(String.format(Locale.ROOT, "%7.1f LAUNCH %s #%d range=%.0f aspect=%.0f offbow=%.0f%n",
											tick / 50.0, rec.owner == 0 ? "A" : "B", t.id(), rec.range, rec.aspect, rec.offBow));
								if (step > 0 && rec.owner == 0) {
									for (var o : live) {
										var q = o.pose().position();
										if (o.ownerId() != t.ownerId())
											log.append(String.format(Locale.ROOT, "%7.1f FOE #%d (%.0f,%.0f,%.0f) h%.1f v%.1f%n", tick / 50.0,
													o.id(), q.x(), q.y(), q.z(), Math.toDegrees(o.pose().heading()), o.speed()));
									}
								}
							}
							double d = foe.hp() > 0 || rec.damage > 0 ? HullGeometry.bowDistanceToHull(t, foe) : 1e9;
							rec.closest = Math.min(rec.closest, d);
							rec.fuel = t.fuelRemaining();
							if (tick % 50 == 0 && t.alive() && foe.hp() > 0) {
								var q = foe.pose().position();
								double len = tp.distanceTo(q);
								boolean hidden = false;
								for (double s = 40; s < len - 40 && !hidden; s += 25)
									hidden = world.terrain().elevationAt(tp.x() + (q.x() - tp.x()) * s / len, tp.y() + (q.y() - tp.y()) * s / len) > tp.z() + (q.z() - tp.z()) * s / len;
								rec.blind += hidden ? 1 : 0;
								rec.spell = hidden ? rec.spell + 1 : 0;
								rec.longest = Math.max(rec.longest, rec.spell);
							}
							rec.lastX = tp.x();
							rec.lastY = tp.y();
							rec.lastZ = tp.z();
							rec.died = tick;
							if (!t.alive()) {
								rec.fate = t.detonated() ? "BOOM" : "LOST";
								double own = HullGeometry.bowDistanceToHull(t, me);
								if (step > 0) {
									for (var o : live) {
										if (o.ownerId() == t.ownerId() || !o.alive())
											continue;
										var q = o.pose().position();
										double gap = q.distanceTo(tp);
										if (gap < 400)
											log.append(String.format(Locale.ROOT, "%7.1f NEAR #%d to #%d: %.0f m, along %.0f, dz %.0f%n", tick / 50.0,
													t.id(), o.id(), gap, (q.x() - tp.x()) * Math.sin(o.pose().heading())
															+ (q.y() - tp.y()) * Math.cos(o.pose().heading()), q.z() - tp.z()));
									}
								}
								if (step > 0)
									log.append(String.format(Locale.ROOT,
											"%7.1f %s %s #%d foeHull=%.1f ownHull=%.0f fuel=%.0f floorGap=%.0f%n", tick / 50.0,
											rec.fate, rec.owner == 0 ? "A" : "B", t.id(), d, own, t.fuelRemaining(),
											tp.z() - world.terrain().elevationAt(tp.x(), tp.y())));
							}
						}
						for (int i = 0; i < 2; i++) {
							var s = subs.get(i);
							int h = s.hp();
							if (h != hp[i]) {
								int lost = hp[i] - h;
								// Attribute to a torpedo that went off this tick, if any.
								for (var t : live) {
									if (!t.alive() && t.detonated() && t.ownerId() != i && lost > 15)
										torps.get(t.id()).damage += lost;
								}
								if (step > 0 && lost > 0)
									log.append(String.format(Locale.ROOT, "%7.1f DAMAGE %s -%d -> %d%n", tick / 50.0,
											i == ia ? "A" : "B", lost, h));
								hp[i] = h;
							}
							if (step > 0 && !Objects.equals(s.status(), status[i]) && s.hp() > 0) {
								String key = s.status() == null ? "" : s.status().replaceAll("[0-9.:-]+", "");
								String old = status[i] == null ? "" : status[i].replaceAll("[0-9.:-]+", "");
								if (!key.equals(old))
									log.append(String.format(Locale.ROOT, "%7.1f STATUS %s %s%n", tick / 50.0,
											i == ia ? "A" : "B", s.status()));
								status[i] = s.status();
							}
							if (step > 0 && s.pingRequested())
								log.append(String.format(Locale.ROOT, "%7.1f PING %s%n", tick / 50.0, i == ia ? "A" : "B"));
						}
						if (step > 0 && tick % step == 0) {
							var sa = subs.get(ia);
							var sb = subs.get(ib);
							var pa = sa.pose().position();
							var pb = sb.pose().position();
							log.append(String.format(Locale.ROOT,
									"%7.1f A(%.0f,%.0f,%.0f h%.0f v%.1f SL%.0f hp%d) B(%.0f,%.0f,%.0f h%.0f v%.1f SL%.0f hp%d) d=%.0f",
									tick / 50.0, pa.x(), pa.y(), pa.z(), Math.toDegrees(sa.pose().heading()), sa.speed(),
									sa.sourceLevelDb(), sa.hp(), pb.x(), pb.y(), pb.z(), Math.toDegrees(sb.pose().heading()),
									sb.speed(), sb.sourceLevelDb(), sb.hp(), pa.distanceTo(pb)));
							for (var t : live) {
								var foe = subs.get(1 - t.ownerId());
								log.append(String.format(Locale.ROOT, " %s%d:%.0f/%.0f@%.0f", t.ownerId() == ia ? "a" : "b",
										t.id() - 1000, HullGeometry.bowDistanceToHull(t, foe), t.speed(), t.pose().position().z()));
							}
							log.append('\n');
						}
					}

					@Override
					public void onMatchEnd() {
					}
				});
		var o = sim.matchOutcome();
		if (o == null)
			throw new IllegalStateException("no outcome");
		var ra = o.controllers().get(ia);
		var rb = o.controllers().get(ib);
		boolean la = ra.hp() > 0 && !ra.forfeited(), lb = rb.hp() > 0 && !rb.forfeited();
		String outcome = la && !lb ? "WIN" : lb && !la ? "LOSS" : "DRAW";
		String reason = ra.forfeited() || rb.forfeited() ? "FORFEIT" : la && lb ? "TIMEOUT" : !la && !lb ? "MUTUAL" : "KILL";
		String forf = (ra.forfeited() ? "A:" + ra.forfeitReason() : "") + (rb.forfeited() ? "B:" + rb.forfeitReason() : "");
		return new Result(game, seed, swap, outcome, reason, o.tick() / 50.0, ra.hp(), rb.hp(), ra.torpedoesFired(),
				rb.torpedoesFired(), ra.cpuNanos() / 1_000_000, List.copyOf(torps.values()), log.toString(), forf);
	}

	public static void main(String[] args) throws Exception {
		var opt = new HashMap<String, String>();
		for (int i = 0; i + 1 < args.length; i += 2)
			opt.put(args[i].replaceFirst("^--", ""), args[i + 1]);
		String a = opt.getOrDefault("a", "self");
		String[] bs = opt.getOrDefault("b", "claude,codex,gemini").split(",");
		int games = Integer.parseInt(opt.getOrDefault("games", "24"));
		long master = Long.parseLong(opt.getOrDefault("seed", "1"));
		int threads = Integer.parseInt(opt.getOrDefault("threads", "16"));
		int minutes = Integer.parseInt(opt.getOrDefault("minutes", "60"));
		int only = Integer.parseInt(opt.getOrDefault("game", "0"));
		double trace = Double.parseDouble(opt.getOrDefault("trace", only > 0 ? "10" : "0"));
		boolean quiet = opt.containsKey("brief");
		String dir = opt.get("logs");
		// --set FIELD=value[,FIELD=value]: tweak a tunable of the submarine for one run
		for (String kv : opt.getOrDefault("set", "").split(",")) {
			if (kv.isEmpty())
				continue;
			var f = OpusSubmarine.class.getDeclaredField(kv.substring(0, kv.indexOf('=')));
			f.setAccessible(true);
			f.setDouble(null, Double.parseDouble(kv.substring(kv.indexOf('=') + 1)));
		}
		PrintStream real = System.out;
		System.setOut(new PrintStream(OutputStream.nullOutputStream()));
		var pool = Executors.newFixedThreadPool(threads);
		int tw = 0, tl = 0, td = 0;
		var all = new LinkedHashMap<String, List<Future<Result>>>();
		for (String b : bs) {
			var rng = new Random(master);
			var fs = new ArrayList<Future<Result>>();
			for (int g = 1; g <= games; g++) {
				long seed = opt.containsKey("world") ? Long.parseUnsignedLong(opt.get("world"), 16) : rng.nextLong();
				if (only > 0 && g != only)
					continue;
				int gg = g;
				fs.add(pool.submit(() -> {
					var r = play(factory(a), factory(b), gg, seed, minutes, dir != null && trace == 0 ? 10 : trace);
					if (dir != null)
						save(dir, b, r);
					return r;
				}));
			}
			all.put(b, fs);
		}
		for (var e : all.entrySet()) {
			int w = 0, l = 0, d = 0;
			long cpu = 0;
			double secs = 0;
			int[] shots = new int[2], hits = new int[2], cripple = new int[2];
			var bad = new StringBuilder();
			for (var f : e.getValue()) {
				var r = f.get();
				switch (r.outcome) {
				case "WIN" -> w++;
				case "LOSS" -> l++;
				default -> d++;
				}
				cpu = Math.max(cpu, r.cpuA);
				secs += r.secs;
				for (var t : r.torps) {
					shots[t.owner]++;
					if (t.damage > 100)
						hits[t.owner]++;
					if (t.damage > 700)
						cripple[t.owner]++;
				}
				if (!r.outcome.equals("WIN") || !r.forfeit.isEmpty())
					bad.append(String.format(Locale.ROOT, "   g%d %s/%s %.0fs hp %d/%d torps %d/%d %s%n", r.game, r.outcome,
							r.reason, r.secs, r.hpA, r.hpB, r.firedA, r.firedB, r.forfeit));
				if (only > 0)
					real.print(r.log);
			}
			int n = e.getValue().size();
			real.printf(Locale.ROOT,
					"%-22s W%d L%d D%d (%.1f) avg %.0fs | A shots/g %.1f hit %d%% cripple %d%% | B shots/g %.1f hit %d%% cripple %d%% | cpuMax %dms%n",
					e.getKey(), w, l, d, 100.0 * (w + 0.5 * d) / n, secs / n, (double) shots[0] / n, pct(hits[0], shots[0]),
					pct(cripple[0], shots[0]), (double) shots[1] / n, pct(hits[1], shots[1]), pct(cripple[1], shots[1]), cpu);
			if (!quiet)
				real.print(bad);
			tw += w;
			tl += l;
			td += d;
		}
		if (bs.length > 1)
			COUNTS.forEach((k, v) -> real.println("COUNT " + k + " x " + v));
			real.printf(Locale.ROOT, "TOTAL W%d L%d D%d  score %.1f%%%n", tw, tl, td,
					100.0 * (tw + 0.5 * td) / Math.max(1, tw + tl + td));
		pool.shutdown();
	}

	private static void save(String dir, String opponent, Result r) throws java.io.IOException {
		Files.createDirectories(Path.of(dir));
		var sb = new StringBuilder(r.log);
		for (var t : r.torps)
			sb.append(String.format(Locale.ROOT,
					"TORP %s #%d t=%.0f range=%.0f aspect=%.0f offbow=%.0f vOwn=%.1f vTgt=%.1f closest=%.1f dmg=%.0f fuel=%.0f %s blind=%d longest=%d%n",
					t.owner == 0 ? "A" : "B", t.id, t.born / 50.0, t.range, t.aspect, t.offBow, t.ownSpeed, t.tgtSpeed,
					t.closest, t.damage, t.fuel, t.fate, t.blind, t.longest));
		sb.append(String.format(Locale.ROOT, "RESULT %s %s %.0fs hp %d/%d cpu %dms%n", r.outcome, r.reason, r.secs, r.hpA, r.hpB, r.cpuA));
		Files.writeString(Path.of(dir, String.format("%s-g%02d-%s.log", opponent.replace(':', '_'), r.game, r.outcome)), sb.toString());
	}

	private static int pct(int a, int b) {
		return b == 0 ? 0 : 100 * a / b;
	}
}

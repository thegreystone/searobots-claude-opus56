package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;

/** For enemy salvos fired while we searched: how long they had been in view, and when we last pinged. Arena seed, logs traced every second. */
final class Surprise {
	public static void main(String[] a) throws Exception {
		var rng = new Random(Long.parseLong(a[0]));
		long[] seeds = new long[200];
		for (int i = 0; i < seeds.length; i++)
			seeds[i] = rng.nextLong();
		var pos = Pattern.compile("A\\((-?\\d+),(-?\\d+),(-?\\d+) h(-?\\d+).*? B\\((-?\\d+),(-?\\d+),(-?\\d+) h(-?\\d+) v(-?[\\d.]+)");
		for (int n = 1; n < a.length; n++) {
			Path[] files;
			try (var s = Files.list(Path.of(a[n]))) {
				files = s.filter(p -> p.toString().endsWith(".log")).sorted().toArray(Path[]::new);
			}
			for (Path f : files) {
				var g = Pattern.compile("(.*)-g(\\d+)-(\\w+)").matcher(f.getFileName().toString());
				if (!g.find())
					continue;
				var w = Worlds.get(MatchConfig.withDefaults(seeds[Integer.parseInt(g.group(2)) - 1]));
				var sea = new Seabed(w.terrain(), w.config().battleArea());
				String st = "SEARCH";
				double view = -1, ping = -99, foePing = -99, last = -999, range = 0, vb = 0;
				int hp = 1000;
				String pending = null;
				double when = 0;
				for (String l : Files.readAllLines(f)) {
					String[] p = l.trim().split(" ", 2);
					double t;
					try {
						t = Double.parseDouble(p[0]);
					} catch (NumberFormatException e) {
						continue;
					}
					String r = p[1];
					if (r.startsWith("STATUS A"))
						st = r.substring(9);
					else if (r.startsWith("PING A"))
						ping = t;
					else if (r.startsWith("PING B"))
						foePing = t;
					else if (r.startsWith("LAUNCH B")) {
						if (st.startsWith("SEARCH") && t - last > 20 && hp > 900) {
							if (pending != null)
								System.out.println(pending + " miss");
							pending = String.format(Locale.ROOT, "%s g%s t=%.0f r=%.0f inview=%.0f ping=%.0f foeping=%.0f foespeed=%.0f", g.group(1), g.group(2), t, range,
									view < 0 ? -1 : t - view, t - ping, t - foePing, vb);
							when = t;
						}
						last = t;
					} else if (r.startsWith("DAMAGE A")) {
						hp = Integer.parseInt(r.replaceAll(".*-> ", "").trim());
						if (pending != null && t - when < 265) {
							System.out.println(pending + " HIT");
							pending = null;
						}
					}
					var m = pos.matcher(l);
					if (m.find()) {
						double[] v = new double[10];
						for (int i = 1; i <= 9; i++)
							v[i] = Double.parseDouble(m.group(i));
						range = Math.hypot(v[1] - v[5], v[2] - v[6]);
						vb = v[9];
						boolean see = sea.sees(v[1], v[2], v[3], v[5], v[6], v[7]);
						if (!see)
							view = -1;
						else if (view < 0)
							view = t;
					}
				}
				if (pending != null)
					System.out.println(pending + " miss");
			}
		}
	}
}

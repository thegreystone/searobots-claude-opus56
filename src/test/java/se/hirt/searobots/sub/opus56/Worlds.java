package se.hirt.searobots.sub.opus56;

import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;

import java.io.IOException;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;

/** Disk cache of generated terrain; generating a world costs as much CPU as simulating a match. */
final class Worlds {
	private static final Path DIR = Path.of(System.getProperty("worlds", "target/worlds"));

	static GeneratedWorld get(MatchConfig cfg) {
		Path f = DIR.resolve(Long.toHexString(cfg.worldSeed()) + ".bin");
		try {
			if (Files.exists(f))
				return load(f, cfg);
			var w = new WorldGenerator().generate(cfg);
			save(f, w);
			return w;
		} catch (IOException e) {
			return new WorldGenerator().generate(cfg);
		}
	}

	private static void save(Path f, GeneratedWorld w) throws IOException {
		Files.createDirectories(DIR);
		var t = w.terrain();
		int n = t.getCols() * t.getRows();
		var b = ByteBuffer.allocate(4096 + n * 8);
		b.putInt(t.getCols()).putInt(t.getRows()).putDouble(t.getOriginX()).putDouble(t.getOriginY()).putDouble(t.getCellSize());
		b.putInt(w.thermalLayers().size());
		for (var l : w.thermalLayers())
			b.putDouble(l.depth()).putDouble(l.thickness()).putDouble(l.temperatureAbove()).putDouble(l.temperatureBelow());
		b.putInt(w.currentField().bands().size());
		for (var c : w.currentField().bands())
			b.putDouble(c.minZ()).putDouble(c.maxZ()).putDouble(c.current().x()).putDouble(c.current().y());
		b.putInt(w.spawnPoints().size());
		for (var p : w.spawnPoints())
			b.putDouble(p.x()).putDouble(p.y()).putDouble(p.z());
		b.position(4096);
		for (int r = 0; r < t.getRows(); r++)
			for (int c = 0; c < t.getCols(); c++)
				b.putDouble(t.elevationAtGrid(c, r));
		Path tmp = Files.createTempFile(DIR, "w", ".tmp");
		Files.write(tmp, b.array());
		Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
	}

	private static GeneratedWorld load(Path f, MatchConfig cfg) throws IOException {
		try (var ch = FileChannel.open(f)) {
			var b = ch.map(FileChannel.MapMode.READ_ONLY, 0, ch.size());
			int cols = b.getInt(), rows = b.getInt();
			double ox = b.getDouble(), oy = b.getDouble(), cell = b.getDouble();
			var layers = new java.util.ArrayList<ThermalLayer>();
			for (int i = b.getInt(); i > 0; i--)
				layers.add(new ThermalLayer(b.getDouble(), b.getDouble(), b.getDouble(), b.getDouble()));
			var bands = new java.util.ArrayList<CurrentField.CurrentBand>();
			for (int i = b.getInt(); i > 0; i--)
				bands.add(new CurrentField.CurrentBand(b.getDouble(), b.getDouble(), new Vec2(b.getDouble(), b.getDouble())));
			var spawns = new java.util.ArrayList<Vec3>();
			for (int i = b.getInt(); i > 0; i--)
				spawns.add(new Vec3(b.getDouble(), b.getDouble(), b.getDouble()));
			double[] e = new double[cols * rows];
			b.position(4096);
			b.asDoubleBuffer().get(e);
			return new GeneratedWorld(cfg, new TerrainMap(e, cols, rows, ox, oy, cell), java.util.List.copyOf(layers),
					new CurrentField(java.util.List.copyOf(bands)), java.util.List.copyOf(spawns));
		}
	}
}

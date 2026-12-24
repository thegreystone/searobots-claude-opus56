package se.hirt.searobots.sub.opus56;

import org.junit.jupiter.api.Test;
import se.hirt.searobots.api.*;
import se.hirt.searobots.engine.*;
import se.hirt.searobots.engine.ships.DefaultAttackSub;

import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.*;

class OpusSubmarineTest {

	/** The league compiles submissions with plain javac against the API alone. */
	@Test
	void sourcesNeedOnlyTheApi() throws Exception {
		var compiler = ToolProvider.getSystemJavaCompiler();
		assertNotNull(compiler, "run the tests on a JDK");
		Path api = Path.of(SubmarineController.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		var args = new ArrayList<>(List.of("--release", "25", "-proc:none", "-cp", api.toString(), "-d",
				Files.createTempDirectory("opus56-javac").toString()));
		try (var files = Files.walk(Path.of("src", "main", "java"))) {
			files.filter(p -> p.toString().endsWith(".java")).forEach(p -> args.add(p.toString()));
		}
		var err = new ByteArrayOutputStream();
		assertEquals(0, compiler.run(null, null, err, args.toArray(String[]::new)), err.toString(StandardCharsets.UTF_8));
	}

	@Test
	void isRegisteredUnderItsLeagueName() {
		var sub = ServiceLoader.load(SubmarineController.class).stream()
				.filter(p -> p.type() == OpusSubmarine.class).findFirst().orElseThrow().get();
		assertEquals("Opus 5.6", sub.name());
		assertEquals("O6", sub.shortName());
	}

	@Test
	void missionSurvivesEncoding() {
		var m = new Mission(Mission.Kind.SCREEN, 1234, 1.5, -2.5, -80, 3.25, -4.5, 0.5, 12, 7, 8, -60, 1, 2, -82);
		assertEquals(m, Mission.decode(m.encode()));
		assertNull(Mission.decode("nonsense"));
		assertNull(Mission.decode(null));
	}

	@Test
	void turnFilterLearnsACircle() {
		var f = new TurnFilter();
		double w = 0.07, v = 14, r = v / w;
		f.initPolar(r, 0, 0, 0, 0, 10, 5, 8);
		for (int s = 1; s <= 40; s++) {
			f.predict(1);
			f.fix(r * Math.cos(w * s), -r * Math.sin(w * s), 0.3, 5, 2);
		}
		assertEquals(w, f.w, 0.02);
		assertEquals(v, f.speedOverGround(), 1.5);
	}

	/** A submarine that runs the moment it hears the launch is still caught from well over a kilometre. */
	@Test
	void torpedoRunsDownAFleeingTarget() {
		var shot = TorpedoRange.run(EvaderBot.Mode.RUN, 1300, 2.0, 0.3, 77, 1, -200);
		assertTrue(shot.damage() > 900, "damage " + shot.damage());
		assertFalse(shot.ownHit());
	}

	@Test
	void patrolsAloneWithinLeagueLimits() {
		var config = MatchConfig.withDefaults(0x56).withMatchDurationTicks(6 * 60 * 50);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(SimulationLoop.ControllerLimits.leagueDefaults());
		int[] hp = {0};
		sim.run(new WorldGenerator().generate(config), List.of(new OpusSubmarine()), List.of(VehicleConfig.submarine()),
				new SimulationListener() {
					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torpedoes) {
						hp[0] = subs.getFirst().hp();
					}

					@Override
					public void onMatchEnd() {
					}
				});
		assertEquals("", sim.forfeitReason(0));
		assertEquals(1000, hp[0], "touched the ground on patrol");
	}

	@Test
	void fightsWithinLeagueLimits() {
		var config = MatchConfig.withDefaults(0x13).withMatchDurationTicks(20 * 60 * 50);
		var sim = new SimulationLoop();
		sim.setSpeedMultiplier(1e9);
		sim.setControllerLimits(SimulationLoop.ControllerLimits.leagueDefaults());
		sim.run(new WorldGenerator().generate(config), List.of(new OpusSubmarine(), new DefaultAttackSub()),
				List.of(VehicleConfig.submarine(), VehicleConfig.submarine()), new SimulationListener() {
					@Override
					public void onTick(long tick, List<SubmarineSnapshot> subs, List<TorpedoSnapshot> torpedoes) {
					}

					@Override
					public void onMatchEnd() {
					}
				});
		assertEquals("", sim.forfeitReason(0));
	}
}

package com.anvilreel;

import static org.junit.Assert.*;

import java.util.*;
import net.runelite.client.config.ConfigItem;
import org.junit.Test;

/** Saved settings carry over: keys stay, and the three that moved units carry their old value over once. */
public class ConfigKeysTest {
	static Set<String> keys() {
		var out = new HashSet<String>();
		for (var m : ReelConfig.class.getMethods()) {
			var ci = m.getAnnotation(ConfigItem.class);
			if (ci != null) out.add(ci.keyName());
		}
		return out;
	}

	@Test public void keysStay() {
		var want = List.of("clipKey", "brbKey", "liveChatInGame", "liveClanChat", "obsAdd", "obsPassword", "keepClips", "obsPerWindow",
			"clipCapGb", "localCapGb", "localRecord", "webhook", "clipPbs", "clipRaids", "clipDrops", "minDropK", "clipKills", "clipPks", "clipDeaths",
			"clipLevels", "obsHost", "obsPort", "orderExpirySec", "clipKeep");
		assertEquals(new HashSet<>(want), keys());
	}

	/** RuneLite's panel cuts a name beside a number or key field at about 22 characters. */
	@Test public void namesFitBesideAField() {
		for (var m : ReelConfig.class.getMethods()) {
			var ci = m.getAnnotation(ConfigItem.class);
			if (ci == null || ci.hidden() || m.getReturnType() == boolean.class || m.getReturnType() == String.class) continue;
			assertTrue(ci.name(), ci.name().length() <= 22);
		}
	}

	static Map<String, String> run(Map<String, String> saved) {
		var m = new HashMap<>(saved);
		ReelPlugin.migrateKeys(m::get, m::put, m::remove);
		return m;
	}

	@Test public void oldValuesMoveOnce() {
		var m = run(Map.of("clipCapMb", "10240", "localCapMb", "300", "minDropGp", "2500000"));
		assertEquals(Map.of("clipCapGb", "10", "localCapGb", "1", "minDropK", "2500"), m);
		assertEquals(m, run(m));
	}

	@Test public void aNewValueWins() {
		assertEquals(Map.of("clipCapGb", "20"), run(Map.of("clipCapMb", "1024", "clipCapGb", "20")));
	}

	@Test public void nothingSavedNothingSet() {
		assertEquals(Map.of(), run(Map.of()));
		assertEquals(Map.of(), run(Map.of("minDropGp", "lots")));
	}
}

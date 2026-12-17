package com.anvilreel;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Every setting the site's replay renderer reads is one the tape records, and every hub plugin it draws is named
 * in what it's told is installed. site-rl-keys.json comes from the site: npx tsx scripts/replay-rl-keys.mts
 * (regenerate it when the renderer starts reading a new setting). Groups the tape doesn't record are listed
 * as known gaps, not failures: recording a new group is a choice, a new key in a recorded group is not.
 */
public class SiteKeysTest {
	static Map<String, List<String>> site() throws Exception {
		try (var in = SiteKeysTest.class.getResourceAsStream("site-rl-keys.json")) {
			return new Gson().fromJson(new InputStreamReader(in, StandardCharsets.UTF_8), new TypeToken<Map<String, List<String>>>() {}.getType());
		}
	}

	@Test public void everyKeyTheRendererReadsIsRecorded() throws Exception {
		var missing = new ArrayList<String>();
		for (var e : site().entrySet()) {
			var g = e.getKey();
			// "$hub": the hub plugins; "sb": the status bars' widget place, put by the tape itself.
			if (g.startsWith("$") || "sb".equals(g) || !SceneTape.GROUP_NAMES.contains(g)) continue;
			var allow = "runelite".equals(g) ? SceneTape.RUNELITE_KEYS : SceneTape.KEYS.get(g);
			for (var k : e.getValue()) {
				// externalPlugins is put from DRAWN_HUB, not read through the allow-list.
				if ("runelite".equals(g) && "externalPlugins".equals(k)) continue;
				if (allow == null || !allow.matcher(k).matches()) missing.add(g + "." + k);
			}
		}
		assertTrue("read by the site, left out of the tape: " + missing, missing.isEmpty());
	}

	@Test public void everyHubPluginTheSiteDrawsIsReportedInstalled() throws Exception {
		var hub = new ArrayList<>(site().get("$hub"));
		hub.removeAll(SceneTape.DRAWN_HUB);
		assertTrue("drawn by the site, never reported installed: " + hub, hub.isEmpty());
	}

	@Test public void theAllowListStillKeepsPrivateKeysOut() {
		for (var k : List.of("filteredWords", "filteredNames", "filteredRegex", "allowedNames", "passphrase", "webhook", "previousPartyId", "partyId"))
			for (var e : SceneTape.KEYS.entrySet()) assertTrue(e.getKey() + "." + k, !e.getValue().matcher(k).matches());
		assertTrue(!SceneTape.RUNELITE_KEYS.matcher("chatfilterplugin").matches());
	}

	static net.runelite.api.MenuEntry entry(int item, int widget) {
		return (net.runelite.api.MenuEntry) java.lang.reflect.Proxy.newProxyInstance(SiteKeysTest.class.getClassLoader(), new Class<?>[]{net.runelite.api.MenuEntry.class},
			(p, m, a) -> "getItemId".equals(m.getName()) ? item : "getParam1".equals(m.getName()) ? widget : null);
	}

	@Test public void hoveredItemOnlyWhereItemStatsShowsIt() {
		assertEquals(23685, SceneTape.hovered(new net.runelite.api.MenuEntry[]{entry(-1, 0), entry(23685, 149 << 16 | 0)}));
		assertEquals(4151, SceneTape.hovered(new net.runelite.api.MenuEntry[]{entry(4151, 387 << 16 | 17)}));
		assertEquals("a ground item or shop: none", -1, SceneTape.hovered(new net.runelite.api.MenuEntry[]{entry(995, 3257)}));
		assertEquals(-1, SceneTape.hovered(new net.runelite.api.MenuEntry[]{entry(4151, 300 << 16 | 2)}));
		assertEquals(-1, SceneTape.hovered(new net.runelite.api.MenuEntry[0]));
	}
}

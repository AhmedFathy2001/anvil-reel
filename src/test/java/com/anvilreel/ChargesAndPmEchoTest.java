package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.runelite.api.ChatMessageType;
import org.junit.Test;

/** Item Charges Improved's charges (ich) and RuneLite's notification echo of a private message. */
public class ChargesAndPmEchoTest {
	@Test public void chargesAreTheWholeNumberKeysOnly() {
		var cfg = Map.of("tumekens_shadow", "2300", "tumekens_shadow_infobox", "true", "tumekens_shadow_overlay", "true", "blazing_blowpipe_storage", "[{\"itemId\":12934}]",
			"ash_sanctifier_status", "ACTIVATED", "kharedsts_memoirs", "141", "archivists_folio", "-1", "Bad Key", "5");
		var keys = new ArrayList<String>();
		cfg.keySet().forEach(k -> keys.add("tictac7x-charges." + k));
		var got = SceneTape.charges((g, k) -> cfg.get(k), p -> keys);
		assertEquals(Map.of("tumekens_shadow", 2300, "kharedsts_memoirs", 141, "archivists_folio", -1), got);
	}

	@Test public void aKeyFrameFoldsEveryChargeSent() {
		Map<String, Object> st = new HashMap<>();
		SceneTape.into(st, new Object[]{0L, 0, null, null, null, Map.of("ich", List.of("a", 1, "b", 2))});
		SceneTape.into(st, new Object[]{1L, 0, null, null, null, Map.of("ich", List.of("b", 5))});
		assertEquals(List.of("a", 1, "b", 5), st.get("ich"));
	}

	@Test public void aPrivateMessagesNotificationIsPrivateToo() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		var gson = new Gson();
		long now = 1_000_000;
		for (int i = 1; i <= 4; i++) {
			rig.now = now;
			if (i == 2) {
				t.liveKinds = Set.of("public", "game");
				t.recKinds = Set.of("public", "game");
				t.chat(ChatMessageType.PRIVATECHAT, "Veyyr", "Disc");
				// RuneLite's Notifier: a console line in its highlight colour.
				t.chat(ChatMessageType.CONSOLE, "RuneLite", "<col=ff0000>Veyyr: Disc</col>");
				t.chat(ChatMessageType.CONSOLE, "RuneLite", "<col=ff0000>Your thrall has died.</col>");
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var live = TapeReader.read(t.cut(now - 3_000, now, gson, true, t.liveKinds)).toString();
		assertFalse("the PM's words", live.contains("Disc"));
		assertTrue("other notifications stay", live.contains("Your thrall has died."));
	}
}

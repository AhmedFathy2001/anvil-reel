package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import java.util.*;
import net.runelite.api.ChatMessageType;
import net.runelite.api.IndexedSprite;
import net.runelite.api.widgets.Widget;
import org.junit.Test;

/** Chat lines as the chat box drew them (cp), where a plugin painted them as drawn (the Anvil plugin's Supporter names), and the icons they name (ci). */
public class ChatDrawnTest {
	static final String PAINTED = "<img=12><img=70><col=ff0000>B</col><col=ee0000>ob</col><img=71>";

	@Test public void aSendersPaintedNameIsTheDrawnName() {
		Object[] line = {41, "<img=12>Bob", "hi"};
		var got = SceneTape.drawnAs(line, List.of("[12:00] [My Clan] " + PAINTED + ":", "hi"));
		assertArrayEquals(new Object[]{41, "<img=12>Bob", "hi", PAINTED, null}, got);
		assertArrayEquals("From / To before a private message's name", new Object[]{3, "Bob", "yo", "<col=ff0000>Bob</col>", null},
			SceneTape.drawnAs(new Object[]{3, "Bob", "yo"}, List.of("From <col=ff0000>Bob</col>:", "yo")));
		assertArrayEquals("drawn as recorded: nothing to add", new Object[]{41, "Bob", "hi", null, null}, SceneTape.drawnAs(new Object[]{41, "Bob", "hi"}, List.of("Bob:", "hi")));
		assertNull("another sender's row", SceneTape.drawnAs(line, List.of("Alice:", "hi")));
		assertNull("other words", SceneTape.drawnAs(line, List.of("Bob:", "hello")));
		assertNull("a typed \"Bob:\" is no sender", SceneTape.drawnAs(line, List.of("Bob: hi")));
	}

	@Test public void aLineOfItsOwnTakesItsPaintedNamesNeverOtherWords() {
		Object[] line = {44, "", "Bob has completed a quest: <col=0000ff>Dragon Slayer</col>"};
		var drawn = "<img=70><col=ff0000>Bob</col> has completed a quest: <col=0000ff>Dragon Slayer</col>";
		assertEquals(drawn, SceneTape.drawnAs(line, List.of("[My Clan]", "[12:00] " + drawn))[4]);
		assertNull("the line as recorded", SceneTape.drawnAs(line, List.of(line[2].toString()))[4]);
		assertNull("other words", SceneTape.drawnAs(line, List.of("Bob has completed a quest: Cook's Assistant")));
	}

	static Widget w(int x, int y, String text) { return TapeRig.fake(Widget.class, Map.of("getText", text, "getOriginalX", x, "getOriginalY", y)); }

	@Test public void theTapeCarriesDrawnLinesAndTheirIconsByKind() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var star = TapeRig.fake(IndexedSprite.class, Map.of("getWidth", 2, "getHeight", 1, "getOriginalWidth", 2, "getOriginalHeight", 1,
			"getPixels", new byte[]{1, 0}, "getPalette", new int[]{0, 0xffd27a}));
		rig.modIcons = new IndexedSprite[72];
		rig.modIcons[70] = star;
		rig.modIcons[71] = star;
		var t = new SceneTape();
		t.liveKinds = Set.of("public");
		long now = 1_000_000;
		for (int i = 1; i <= 5; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.CLAN_CHAT, "Bob", "clan hi");
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", "public hi");
				t.chat(ChatMessageType.PUBLICCHAT, "Alice", "plain");
			}
			if (i == 3) {
				var kids = new Widget[]{w(0, 0, "[My Clan] <col=ff0000>Bob</col>:"), w(90, 0, "clan hi"), w(0, 14, "<img=70><col=ff0000>Bob</col><img=71>:"), w(60, 14, "public hi"), w(0, 28, "Alice:"), w(40, 28, "plain")};
				rig.chatArea = TapeRig.fake(Widget.class, Map.of("getDynamicChildren", kids));
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var gson = new Gson();
		var rec = TapeReader.read(t.cut(now - 4_000, now, gson, true)).toString();
		assertTrue(rec, rec.contains("<col=ff0000>Bob</col>") && rec.contains("<img=70><col=ff0000>Bob</col><img=71>"));
		assertFalse("only painted lines", rec.contains("\"plain\",null"));
		assertTrue("the icons by hash", rec.contains("\"70\"") && rec.contains("$img"));
		var live = TapeReader.read(t.cut(now - 4_000, now, gson, true, t.liveKinds)).toString();
		assertTrue(live, live.contains("<img=70><col=ff0000>Bob</col><img=71>"));
		assertFalse("a clan line's drawn form goes with its kind", live.contains("[My Clan]") || live.contains("clan hi"));
		assertTrue("the icon's PNG held to send", t.assets().get(0).size() >= 1);
	}
}

package com.anvilreel;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import net.runelite.api.ChatMessageType;
import org.junit.Test;

/**
 * Chat lines as the client draws them: the channel a clan line came in ("[My Clan]"), the sender's rank and account
 * icons, and a drop broadcast's value never lost. And the logout tab's text, written in parts the client gives a content type.
 */
public class ChatLookTest {
	@Test public void aClanLineCarriesItsChannelAfterAnEmptyFourth() {
		var t = new SceneTape();
		t.chat(ChatMessageType.CLAN_CHAT, "Alice", "gz", 5, "My Clan");
		t.chat(ChatMessageType.GAMEMESSAGE, "", "Welcome.", 6, "");
		assertArrayEquals(new Object[]{41, "Alice", "gz", null, "My Clan"}, t.chat.get(0));
		assertEquals("no channel: three elements as before", 3, t.chat.get(1).length);
	}

	@Test public void theNameAsDrawnKeepsItsIconsOnly() {
		assertEquals("<img=46>Alice", SceneTape.name("<img=46><col=ff0000>Alice</col>"));
		assertEquals("Anvil Plugin", SceneTape.name("<u>Anvil Plugin</u>"));
		var t = new SceneTape();
		t.chat(ChatMessageType.CLAN_CHAT, "Alice", "gz", 7, "My Clan");
		t.coloured(7, "<col=7f0000>gz</col>", "<img=46>Alice");
		assertEquals("<img=46>Alice", t.chat.get(0)[1]);
		assertEquals("<col=7f0000>gz</col>", t.chat.get(0)[2]);
	}

	@Test public void aDropBroadcastKeepsItsValue() {
		var t = new SceneTape();
		var raw = "Big\u00a0Bob received a drop: Ice element staff crown (2,924,002 coins) from Eldric the Ice King.";
		t.chat(ChatMessageType.CLAN_MESSAGE, "", raw, 8, "My Clan");
		// The chat box's colouring sees the line before the value is written in.
		t.coloured(8, "<img=2> Big\u00a0Bob received a drop: Ice element staff crown ( coins) from Eldric the Ice King.", "");
		assertEquals("<img=2> " + raw, t.chat.get(0)[2]);
		// Only that price, in that slot: anything else a plugin changed is the drawn line's.
		assertEquals("<col=ff0000>(363/1738)</col>", SceneTape.kept("(363/1738)", "<col=ff0000>(363/1738)</col>"));
		assertEquals("call me on ****", SceneTape.kept("call me on 5551234", "call me on ****"));
		assertEquals("the price back, the censoring kept", "you are a ****** (5 coins)", SceneTape.kept("you are a badword (5 coins)", "you are a ****** ( coins)"));
		assertEquals("hop to World XXX", SceneTape.kept("hop to World 302", "hop to World XXX"));
		assertEquals("no slot: as drawn", "a drop (coins!)", SceneTape.kept("a drop (2,000 coins)", "a drop (coins!)"));
	}

	/** A quest broadcast reaches the filter and the colouring before its quest's name is written in: the name goes back after. */
	@Test public void aQuestBroadcastKeepsItsQuestName() {
		var t = new SceneTape();
		var raw = "Fruitytu has completed a quest: <col=0a1e8c>The Writing's on the Wall</col>";
		t.chat(ChatMessageType.CLAN_MESSAGE, "", raw, 9, "The AFK Spot");
		t.shown(9, "Fruitytu has completed a quest: ", false);
		t.coloured(9, "<img=2> Fruitytu has completed a quest: ", "");
		assertEquals("<img=2> " + raw, t.chat.get(0)[2]);
		// Not a broadcast, or not the start of the line word for word: as they saw it.
		t.chat(ChatMessageType.PUBLICCHAT, "A", "hello there friend", 10);
		t.shown(10, "hello there", false);
		assertEquals("hello there", t.chat.get(1)[2]);
		assertEquals("x ****", SceneTape.tail("x badword y", "x ****"));
		assertEquals("same", SceneTape.tail("same", "same"));
	}

	/** A clan chat line's sender with the clan rank icon the chat box draws before it, kept when the name is read again. */
	@Test public void aClanLineCarriesItsSendersRankIcon() {
		var t = new SceneTape();
		t.chat(ChatMessageType.CLAN_CHAT, "Yakatak", "Omg wc", 11, "The AFK Spot", "<img=72>");
		assertEquals("<img=72>Yakatak", t.chat.get(0)[1]);
		t.coloured(11, "Omg wc", "Yakatak");
		assertEquals("<img=72>Yakatak", t.chat.get(0)[1]);
		t.chat(ChatMessageType.CLAN_CHAT, "Alice", "gz", 12, "The AFK Spot", "<img=72>");
		t.coloured(12, "gz", "<img=46>Alice");
		assertEquals("a name with its own icon keeps it", "<img=46>Alice", t.chat.get(1)[1]);
	}

	/** Chat Filter's verdict always wins: never a word, number or world put back. */
	@Test public void chatFilterIsNeverUndone() {
		var t = new SceneTape();
		t.chat(ChatMessageType.PUBLICCHAT, "A", "sell 2,000 coins badword", 3);
		t.shown(3, "sell ****** ******", false);
		assertEquals("sell ****** ******", t.chat.get(0)[2]);
		t.chat(ChatMessageType.CLAN_MESSAGE, "", "x received a drop: y (2,000 coins)", 4, "C");
		t.shown(4, "x received a drop: y ( coins)", false);
		assertEquals("x received a drop: y ( coins)", t.chat.get(1)[2]);
	}

	/** World Hider on: the switcher's bare world numbers as XXX even where its settings show them. */
	@Test public void worldSwitcherRowsMaskedWhileWorldHiderIsOn() {
		try {
			SceneTape.hw = true;
			assertEquals("XXX", SceneTape.hideList("302"));
			assertEquals("XXX", SceneTape.hideList("599"));
			assertEquals("1019", SceneTape.hideList("1019"));
			assertEquals("Trade - Free", SceneTape.hideList("Trade - Free"));
			assertEquals("Current world - XXX", SceneTape.hideList("Current world - 302"));
			assertEquals("2,924", SceneTape.hideList("2,924"));
		} finally {
			SceneTape.hw = false;
		}
		assertEquals("302", SceneTape.hideList("302"));
	}

	@Test public void worldNumbersOnlyAsXxx() {
		try {
			SceneTape.hw = true;
			assertEquals("Current world - XXX", SceneTape.hide("Current world - 302"));
			assertEquals("(2,924,002 coins)", SceneTape.hide("(2,924,002 coins)"));
			var t = new SceneTape();
			t.chat(ChatMessageType.CLAN_MESSAGE, "", "Bob received a drop: crown (2,924,002 coins)", 9, "My Clan");
			assertEquals("Bob received a drop: crown (2,924,002 coins)", t.chat.get(0)[2]);
		} finally {
			SceneTape.hw = false;
		}
	}

	/** The logout tab: "Click here to logout" is a text part with a content type (205): recorded as both. */
	@Test public void textInAContentTypedPartGoes() {
		var w = (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(ChatLookTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 182 << 16 | 8;
				case "getType": return 4;
				case "getContentType": return 205;
				case "getCanvasLocation": return new net.runelite.api.Point(698, 291);
				case "getWidth": return 190;
				case "getHeight": return 211;
				case "getText": return "Click here to logout";
				case "getFontId": return 496;
				case "getTextColor": return 0xffffff;
				case "getXTextAlignment": case "getYTextAlignment": return 1;
				case "getTextShadowed": return true;
				case "getSpriteId": case "getItemId": return -1;
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(w, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		var l = (List<?>) u.get("w182");
		assertArrayEquals(new int[]{4, 698, 291, 190, 211, 205, -1}, (int[]) l.get(0));
		assertEquals(List.of(1, 698, 291, 190, 211, 496, 0xffffff, 1, 1, 1, "Click here to logout"), l.get(1));
	}

	/** A widget of group 69 for the switcher tests: type, place, size, text or sprite, scroll height, nested children. */
	static net.runelite.api.widgets.Widget part(int type, int x, int y, int w, int h, String text, int sprite, int scrollH, net.runelite.api.widgets.Widget... kids) {
		return (net.runelite.api.widgets.Widget) java.lang.reflect.Proxy.newProxyInstance(ChatLookTest.class.getClassLoader(), new Class[]{net.runelite.api.widgets.Widget.class}, (p, m, a) -> {
			switch (m.getName()) {
				case "getId": return 69 << 16 | 3;
				case "getType": return type;
				case "getCanvasLocation": return new net.runelite.api.Point(x, y);
				case "getWidth": return w;
				case "getHeight": return h;
				case "getScrollHeight": return scrollH;
				case "getText": return text;
				case "getSpriteId": return sprite;
				case "getItemId": return -1;
				case "getNestedChildren": return kids;
				default: return m.getReturnType() == int.class ? 0 : m.getReturnType() == boolean.class ? false : null;
			}
		});
	}

	static List<?> switcher() {
		// The frame (a sprite), the title, a tab's text, then the list: a row with its number, flag, activity, count, star and the current world's highlight.
		var list = part(0, 10, 40, 200, 100, "", -1, 400,
			part(3, 10, 40, 200, 16, "", -1, 0),
			part(4, 12, 40, 30, 16, "302", -1, 0),
			part(5, 44, 40, 20, 16, "", 1110, 0),
			part(4, 66, 40, 40, 16, "614", -1, 0),
			part(4, 110, 40, 90, 16, "Barbarian Assault", -1, 0),
			part(5, 200, 40, 10, 16, "", 1095, 0));
		var root = part(0, 0, 0, 220, 160, "", -1, 0,
			part(5, 0, 0, 220, 160, "", 535, 0),
			part(4, 0, 0, 220, 20, "Current world - 302", -1, 0),
			part(4, 0, 20, 60, 16, "World", -1, 0),
			list);
		var u = new LinkedHashMap<String, Object>();
		u.put("sl", new ArrayList<int[]>());
		SceneTape.walk(root, u, 0, 1 << 20, 0, 1 << 20, -1, -1);
		return (List<?>) u.get("w69");
	}

	static String show(List<?> l) {
		var sb = new StringBuilder();
		for (var o : l) sb.append(o instanceof int[] ? java.util.Arrays.toString((int[]) o) : o.toString()).append(';');
		return sb.toString();
	}

	/** World Hider on: every part of a list row masked or gone (an activity, a count, the flag, the current world's highlight), the frame, title and tabs kept. */
	@Test public void worldSwitcherRowsFailClosed() {
		try {
			SceneTape.hw = true;
			var s = show(switcher());
			assertTrue(s, s.contains("535") && s.contains("Current world - XXX") && s.contains("World"));
			for (var leak : new String[]{"302", "614", "Barbarian", "1110", "1095", "[3, "}) assertFalse(leak + " in " + s, s.contains(leak));
			assertEquals("each row text as XXX", 3, java.util.Arrays.stream(s.split(";")).filter(x -> x.endsWith(", XXX]")).count());
			SceneTape.hideRows = true;
			var none = show(switcher());
			assertFalse(none, none.contains(", XXX]"));
			assertTrue(none, none.contains("Current world - XXX") && none.contains("535"));
		} finally {
			SceneTape.hw = false;
			SceneTape.hideRows = false;
		}
		var off = show(switcher());
		assertTrue("World Hider off: as shown", off.contains("Barbarian Assault") && off.contains("302") && off.contains("1110"));
	}

	/** World Hider on: the switcher's list as if at the top: scroll offset 0, the dragger right under the up arrow. */
	@Test public void worldSwitcherScrollPinnedToTop() {
		var u = new LinkedHashMap<String, Object>();
		var sl = new ArrayList<int[]>();
		sl.add(new int[]{69 << 16 | 16, 10, 40, 200, 100, 0, 380});
		sl.add(new int[]{12 << 16 | 10, 0, 0, 10, 10, 0, 50});
		u.put("sl", sl);
		var l = new ArrayList<Object>(List.of(new int[]{0, 210, 40, 16, 16, 773, 0, 0}, new int[]{0, 210, 56, 16, 60, 792, 0, 0},
			new int[]{0, 210, 90, 16, 5, 789, 0, 0}, new int[]{0, 210, 95, 16, 10, 790, 0, 0}, new int[]{0, 210, 105, 16, 5, 791, 0, 0}, new int[]{0, 0, 0, 220, 160, 535, 0, 0}));
		u.put("w69", l);
		SceneTape.pinSwitcher(u);
		assertEquals(0, sl.get(0)[6]);
		assertEquals("another interface's scroll kept", 50, sl.get(1)[6]);
		assertEquals(56, ((int[]) l.get(2))[2]);
		assertEquals(61, ((int[]) l.get(3))[2]);
		assertEquals(71, ((int[]) l.get(4))[2]);
		assertEquals("the track stays", 56, ((int[]) l.get(1))[2]);
	}

	/** Reel's own lines read as Anvil's: "[Anvil Reel]" in the site's tag colour or Anvil gold, the text in Anvil's tones. */
	@Test public void reelLinesFollowAnvilsLook() {
		assertEquals("<col=ffd700>[Anvil Reel]</col> <col=ff5c5c>Hi</col>", Util.chatLine(null, "Hi", false, false));
		assertEquals("<col=7a5600>[Anvil Reel]</col> <col=8f1515>Hi</col>", Util.chatLine(null, "Hi", false, true));
		assertEquals("<col=ffd700>[Anvil Reel]</col> <col=ff3b3b>No</col>", Util.chatLine(null, "No", true, false));
		assertEquals("<col=7a5600>[Anvil Reel]</col> <col=9e0000>No</col>", Util.chatLine(null, "No", true, true));
		var custom = Util.obj("palette", "custom", "tag", "ff66ff", "text", "123456", "warn", "ff0000");
		var line = Util.chatLine(custom, "Hi", false, false);
		assertTrue(line, line.startsWith("<col=ff66ff>[Anvil Reel]</col> <col="));
		assertFalse("a too-dark custom text is lifted on the dark box", line.contains("<col=123456>"));
		assertEquals("<col=ffffff>Hi</col>", Util.chatLine(Util.obj("palette", "plain"), "Hi", false, false).replaceFirst(".*</col> ", ""));
		assertEquals("a bad colour falls back to gold", "<col=ffd700>", Util.chatLine(Util.obj("tag", "zz"), "x", false, false).substring(0, 12));
	}
}

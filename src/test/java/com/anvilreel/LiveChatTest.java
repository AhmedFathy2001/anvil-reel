package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import net.runelite.api.ChatMessageType;
import org.junit.Test;

/** Viewers' live chat in the game's chat box: plain, paced, and never in the tape. */
public class LiveChatTest {
	@Test public void tagsAndBracketsAreStrippedAndTheLineIsCapped() {
		var l = LiveChat.line("<col=ff0000>Zezima</col>", "<img=1><col=ffff00>Trade</col> me <lt>gt> <b>now</b>\n" + "x".repeat(200));
		assertTrue(l.startsWith(LiveChat.MARK + "Zezima: Trade me "));
		var body = l.substring(LiveChat.MARK.length());
		assertFalse("no tags left from the viewer", body.contains("<") || body.contains(">") || body.contains("\n"));
		assertTrue(body.length() <= LiveChat.NAME + 2 + LiveChat.MAX);
		assertEquals(LiveChat.MAX, LiveChat.clean("y".repeat(500), LiveChat.MAX).length());
		assertNull("nothing left to say", LiveChat.line("Bob", "<b></b>  "));
		assertNull(LiveChat.line("<b></b>", "hi"));
		assertFalse("an unclosed tag can't open", LiveChat.clean("a <col=ff00 b", 80).contains("<"));
		for (var evil : new String[]{"<col=ff0000", "hi <img=12", "<img=1", "x<lt>col=ff0000<gt>y", "<lt>img=1<gt>", ">><<col=ff0000>>", "a<", "<"}) {
			var l2 = LiveChat.line(evil + "Name", evil + " tail");
			var inner = l2.substring(LiveChat.MARK.length());
			assertFalse(evil, inner.contains("<") || inner.contains(">"));
			assertFalse(evil, inner.contains("lt>") || inner.contains("<gt"));
		}
	}

	@Test public void shownAsReelsOwnLines() {
		var l = LiveChat.shown(LiveChat.line("Zezima", "gz"), null, false);
		assertTrue(l.startsWith(LiveChat.MARK));
		assertEquals(LiveChat.MARK + Util.chatLine(null, "Zezima: gz", false, false), l);
		assertTrue(l.contains("[Anvil Reel]"));
	}

	@Test public void oneLineASecondAndABurstBecomesACount() {
		var c = new LiveChat();
		long now = 10_000_000;
		for (int i = 0; i < 10; i++) c.add("V" + i, "hi " + i, now, now);
		c.add("Old", "stale", now - 60_000, now);
		assertTrue(c.next(now).endsWith("V0: hi 0"));
		assertNull("not within a second", c.next(now + 500));
		assertTrue(c.next(now + 1_000).endsWith("V1: hi 1"));
		assertTrue(c.next(now + 2_000).endsWith("V2: hi 2"));
		assertEquals(LiveChat.MARK + "+7 more on Anvil", c.next(now + 3_000));
		assertNull("the stale line never shows", c.next(now + 4_000));
		c.add("A", "b", now, now);
		c.clear();
		assertNull(c.next(now + 9_000));
	}

	@Test public void liveChatLinesAreNeverRecorded() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		long now = 1_000_000;
		for (int i = 1; i <= 4; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.CONSOLE, "", LiveChat.line("Viewer", "secret viewer line"), 7);
				// As shown: in any look, on either chat box, the mark keeps it off.
				var look = new com.google.gson.JsonParser().parse("{\"palette\":\"custom\",\"tag\":\"#3fa7d6\",\"text\":\"#00ff00\"}").getAsJsonObject();
				t.chat(ChatMessageType.CONSOLE, "", LiveChat.shown(LiveChat.line("Viewer", "custom look line"), look, true), 8);
				t.chat(ChatMessageType.CONSOLE, "", LiveChat.shown(LiveChat.line("Viewer", "default look line"), null, false), 9);
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", LiveChat.MARK + "a player's line");
				t.chat(ChatMessageType.CONSOLE, "", "other console line");
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var rec = TapeReader.read(t.cut(now - 3_000, now, new Gson(), true)).toString();
		assertFalse(rec.contains("secret viewer line") || rec.contains("custom look line") || rec.contains("default look line"));
		assertTrue(rec.contains("other console line") && rec.contains("a player's line"));
	}

	/** Party: only whether you're in one with someone else; never other members' names or stats. */
	@Test public void partyIsOneFlagNeverOtherMembers() throws Exception {
		assertEquals(0, SceneTape.inParty(null, true));
		var src = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("src/main/java/com/anvilreel/SceneTape.java")));
		assertFalse(src.contains("\"pm\""));
		assertFalse(src.contains("getDisplayName") || src.contains("getStatBoost") || src.contains("getSpecEnergy"));
		assertTrue(src.contains("\"py\", inParty(party,"));
	}
}

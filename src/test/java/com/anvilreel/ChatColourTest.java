package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import net.runelite.api.ChatMessageType;
import org.junit.Test;

/** Chat lines recorded with RuneLite's colours as the chat box draws them (colorChatMessage), the first time only. */
public class ChatColourTest {
	@Test public void aLineTakesTheColoursItIsDrawnWith() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		long now = 1_000_000;
		for (int i = 1; i <= 4; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.CONSOLE, "", "You are now out of combat!", 21);
				t.chat(ChatMessageType.GAMEMESSAGE, "", "plain line", 22);
				t.chat(ChatMessageType.PUBLICCHAT, "A", "gone line", 23);
				t.shown(23, "gone line", true);
				t.coloured(21, "<col=ef1020>You are now out of combat!</col>");
				t.coloured(21, "<col=00ff00>You are now out of combat!</col>");
				t.coloured(23, "<col=ef1020>gone line</col>");
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var rec = TapeReader.read(t.cut(now - 3_000, now, new Gson(), true)).toString();
		assertTrue(rec, rec.contains("<col=ef1020>You are now out of combat!</col>"));
		assertFalse("the first colouring kept", rec.contains("00ff00"));
		assertTrue("never coloured: as it came", rec.contains("plain line"));
		assertFalse("removed by Chat Filter: stays gone", rec.contains("gone line"));
	}
}

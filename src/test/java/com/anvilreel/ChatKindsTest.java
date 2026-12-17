package com.anvilreel;

import static org.junit.Assert.*;

import com.google.gson.Gson;
import java.util.List;
import java.util.Set;
import net.runelite.api.ChatMessageType;
import org.junit.Test;

/** Chat by kind, as the site's "What chat shows on stream" switches say: each cut keeps only its kinds; private messages recorded only when shown somewhere. */
public class ChatKindsTest {
	@Test public void everyTypeHasTheSitesKind() {
		assertEquals("public", SceneTape.kind(ChatMessageType.PUBLICCHAT));
		assertEquals("public", SceneTape.kind(ChatMessageType.MODCHAT));
		assertEquals("clan", SceneTape.kind(ChatMessageType.CLAN_CHAT));
		assertEquals("clan", SceneTape.kind(ChatMessageType.CLAN_MESSAGE));
		assertEquals("clan", SceneTape.kind(ChatMessageType.CLAN_GUEST_CHAT));
		assertEquals("clan", SceneTape.kind(ChatMessageType.CHALREQ_CLANCHAT));
		assertEquals("friends", SceneTape.kind(ChatMessageType.FRIENDSCHAT));
		assertEquals("friends", SceneTape.kind(ChatMessageType.FRIENDSCHATNOTIFICATION));
		assertEquals("gim", SceneTape.kind(ChatMessageType.CLAN_GIM_CHAT));
		assertEquals("gim", SceneTape.kind(ChatMessageType.CLAN_GIM_GROUP_WITH));
		assertEquals("private", SceneTape.kind(ChatMessageType.PRIVATECHAT));
		assertEquals("private", SceneTape.kind(ChatMessageType.PRIVATECHATOUT));
		assertEquals("private", SceneTape.kind(ChatMessageType.LOGINLOGOUTNOTIFICATION));
		assertEquals("trade", SceneTape.kind(ChatMessageType.TRADEREQ));
		assertEquals("trade", SceneTape.kind(ChatMessageType.CHALREQ_TRADE));
		assertEquals("game", SceneTape.kind(ChatMessageType.GAMEMESSAGE));
		assertEquals("game", SceneTape.kind(ChatMessageType.UNKNOWN));
		for (var t : ChatMessageType.values())
			if (SceneTape.GROUP_CHAT.contains(t)) assertTrue(t.name(), Set.of("clan", "friends", "gim").contains(SceneTape.kind(t)));
	}

	@Test public void eachCutKeepsItsKindsAndPmsOnlyWhenShown() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		var gson = new Gson();
		long now = 1_000_000;
		for (int i = 1; i <= 5; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.PRIVATECHAT, "Alice", "pm while off");
				t.liveKinds = Set.of("public", "private");
				t.recKinds = Set.of("public", "clan", "game");
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", "public line");
				t.chat(ChatMessageType.CLAN_CHAT, "Clanmate", "clan line");
				t.chat(ChatMessageType.PRIVATECHAT, "Alice", "pm while on");
				t.chat(ChatMessageType.GAMEMESSAGE, "", "game line");
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var live = TapeReader.read(t.cut(now - 3_000, now, gson, true, t.liveKinds)).toString();
		assertTrue(live.contains("public line") && live.contains("pm while on"));
		for (var no : List.of("clan line", "game line", "pm while off")) assertFalse(no, live.contains(no));
		var rec = TapeReader.read(t.cut(now - 3_000, now, gson, true)).toString();
		assertTrue(rec.contains("clan line") && rec.contains("game line") && rec.contains("public line"));
		assertFalse("PMs off in recordings", rec.contains("pm while"));
	}
}

package com.anvilreel;

import static org.junit.Assert.*;
import com.google.gson.Gson;
import java.util.*;
import net.runelite.api.ChatMessageType;
import org.junit.*;

/** Hub audit fixes: World Hider known the moment it's switched; a public live stream's group chat left out; RuneLite settings allow-listed. */
public class AuditFixesTest {
	@After public void off() { SceneTape.hw = false; }

	@Test public void worldHiderSwitchedOnScrubsAtOnceNotAtTheNextMapLoad() {
		Map<String, String> cfg = new HashMap<>(Map.of("runelite.externalPlugins", "tile-packs, world-hider"));
		SceneTape.hw = SceneTape.hiderOn((g, k) -> cfg.get(g + "." + k));
		assertTrue("installed and not switched off", SceneTape.hw);
		assertEquals("hop to wXXX", SceneTape.hide("hop to w330"));
		cfg.put("runelite.worldhiderplugin", "false");
		assertFalse(SceneTape.hiderOn((g, k) -> cfg.get(g + "." + k)));
		cfg.remove("runelite.worldhiderplugin");
		cfg.put("runelite.externalPlugins", "world-hider-extra");
		assertFalse("only that plugin", SceneTape.hiderOn((g, k) -> cfg.get(g + "." + k)));
	}

	@Test public void onlyTheRuneLiteSettingsTheSiteDrawsAreSent() {
		var k = SceneTape.RUNELITE_KEYS;
		for (var ok : List.of("fontType", "infoBoxSize", "overlayBackgroundColor", "XpGlobesOverlay_preferredLocation", "worldhiderplugin", "gpuplugin")) assertTrue(ok, k.matcher(ok).matches());
		for (var no : List.of("externalPlugins", "username", "somesecretplugin", "lastLoginBookmark")) assertFalse(no, k.matcher(no).matches());
	}

	@Test public void aPublicLiveCutLeavesOutGroupChatAndYourRecordingKeepsIt() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		var gson = new Gson();
		long now = 1_000_000;
		for (int i = 1; i <= 5; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.PUBLICCHAT, "Bob", "public line");
				t.chat(ChatMessageType.CLAN_CHAT, "Clanmate", "clan line");
				t.chat(ChatMessageType.FRIENDSCHAT, "Pal", "fc line");
				t.chat(ChatMessageType.CLAN_GIM_CHAT, "Gim", "gim line");
				t.chat(ChatMessageType.CLAN_GIM_MESSAGE, "", "gim notice");
				t.chat(ChatMessageType.FRIENDSCHATNOTIFICATION, "", "fc notice");
				t.chat(ChatMessageType.CLAN_MESSAGE, "", "clan notice");
				t.chat(ChatMessageType.CLAN_GUEST_MESSAGE, "", "guest notice");
				t.chat(ChatMessageType.UNKNOWN, "", "unknown line");
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var live = TapeReader.read(t.cut(now - 3_000, now, gson, true, t.liveKinds)).toString();
		assertTrue(live.contains("public line"));
		for (var g : List.of("clan line", "fc line", "gim line", "gim notice", "fc notice", "clan notice", "guest notice")) assertFalse(g, live.contains(g));
		assertTrue("UNKNOWN shares GIM's -1 and still goes", live.contains("unknown line"));
		var rec = TapeReader.read(t.cut(now - 3_000, now, gson, true)).toString();
		assertTrue(rec.contains("clan line") && rec.contains("gim line"));
	}

	/** Every ChatMessageType is either group chat or not, by name: a new one fails here until it's sorted. */
	@Test public void everyChatTypeIsSortedIntoGroupChatOrNot() {
		var group = Set.of("FRIENDSCHAT", "FRIENDSCHATNOTIFICATION", "CHALREQ_FRIENDSCHAT", "CLAN_CHAT", "CLAN_MESSAGE", "CLAN_GUEST_CHAT", "CLAN_GUEST_MESSAGE",
			"CHALREQ_CLANCHAT", "CLAN_CREATION_INVITATION", "CLAN_GIM_CHAT", "CLAN_GIM_MESSAGE", "CLAN_GIM_FORM_GROUP", "CLAN_GIM_GROUP_WITH");
		var not = Set.of("GAMEMESSAGE", "MODCHAT", "PUBLICCHAT", "PRIVATECHAT", "ENGINE", "LOGINLOGOUTNOTIFICATION", "PRIVATECHATOUT", "MODPRIVATECHAT", "TRADE_SENT",
			"BROADCAST", "SNAPSHOTFEEDBACK", "ITEM_EXAMINE", "NPC_EXAMINE", "OBJECT_EXAMINE", "FRIENDNOTIFICATION", "IGNORENOTIFICATION", "AUTOTYPER", "MODAUTOTYPER",
			"CONSOLE", "TRADEREQ", "TRADE", "CHALREQ_TRADE", "SPAM", "PLAYERRELATED", "TENSECTIMEOUT", "WELCOME", "DIALOG", "MESBOX", "NPC_SAY", "DIDYOUKNOW",
			"LEVELUPMESSAGE", "UNKNOWN");
		for (var t : ChatMessageType.values()) {
			assertTrue("sort the new chat type " + t + " into group chat or not", group.contains(t.name()) || not.contains(t.name()));
			assertEquals(t.name(), group.contains(t.name()), SceneTape.GROUP_CHAT.contains(t));
		}
	}

	@Test public void chatIsRecordedAsTheChatBoxShowedItAfterChatFilter() throws Exception {
		var rig = new TapeRig(2, 2, 5, 5, 100);
		var t = new SceneTape();
		long now = 1_000_000;
		for (int i = 1; i <= 4; i++) {
			rig.now = now;
			if (i == 2) {
				t.chat(ChatMessageType.PUBLICCHAT, "A", "you are a badword", 11);
				t.chat(ChatMessageType.PUBLICCHAT, "B", "spam spam spam", 12);
				t.chat(ChatMessageType.PUBLICCHAT, "C", "hello", 13);
				t.shown(11, "you are a ******", false);
				t.shown(12, "spam spam spam", true);
				t.shown(11, "you are a badword", false);
			}
			now += 600;
			TapeRig.on(t, "tick", rig.client, rig.cm, rig.ib, now);
		}
		var rec = TapeReader.read(t.cut(now - 3_000, now, new Gson(), true)).toString();
		assertTrue(rec.contains("you are a ******") && rec.contains("hello"));
		assertFalse("censored as shown, the first verdict kept", rec.contains("badword"));
		assertFalse("removed by Chat Filter: not recorded", rec.contains("spam"));
	}

	@Test public void worldHiderMasksAWorldNumberTagsSplitOrNot() {
		boolean was = SceneTape.hw;
		SceneTape.hw = true;
		try {
			for (var s : List.of("join w<col=ff0000>302", "join w3<col=ff0000>0</col>2", "World <col=00ff00>302</col> now", "w<img=1>302"))
				assertFalse(s, SceneTape.chatText(s).matches("(?s).*3\\D*0\\D*2.*"));
			assertEquals("join w XXX", SceneTape.chatText("join w<col=ff0000>302"));
			assertEquals("colours kept with no world in the line", "<col=ff0000>hi</col>", SceneTape.chatText("<col=ff0000>hi</col>"));
			for (var s : List.of("World <br>301", "World<br>301", "Wor<col=ff0000>ld 301", "Hop to<br>w<col=ff0000>301</col>", "Wor<col=ff0000>ld 3<col=ffffff>01", "World 3<br>01"))
				assertFalse(s, SceneTape.chatText(s).matches("(?s).*\\d.*"));
			assertEquals("World XXX", SceneTape.chatText("World<br>301"));
			assertEquals("Wor ld X XX", SceneTape.chatText("Wor<col=ff0000>ld 3<col=ffffff>01"));
			assertEquals("line breaks kept with no world in the line", "a<br>b 3", SceneTape.chatText("a<br>b 3"));
		} finally {
			SceneTape.hw = was;
		}
	}
}

package com.anvilreel;

import net.runelite.client.config.*;

/**
 * Reel's settings, in plain words. Most people never open this: the side panel does sign-in, recording, going
 * live and OBS setup, and once signed in the rest comes from the person's settings on anvilosrs.com. Key names
 * never change (a renamed key loses everyone's setting); only names, descriptions, sections and order do. The one
 * exception, the disk caps and smallest drop moving to units that fit the field (GB, thousands of gp), carries the old
 * value over once (ReelPlugin.migrateKeys).
 */
@ConfigGroup(ReelConfig.GROUP)
public interface ReelConfig extends Config {
	String GROUP = "anvilreel";

	@ConfigSection(name = "Going live", description = "Who can watch, the delay and which chat viewers see are set on anvilosrs.com (Settings, Clips).", position = 1)
	String live = "liveSection";

	@ConfigSection(name = "Clips & OBS", description = "Video clips need OBS, a free recording app. Reel's side panel walks you through setting it up.", position = 2)
	String obs = "obsSection";

	@ConfigSection(name = "Hotkeys", description = "Keys for saving a clip and hiding your screen.", position = 3)
	String keys = "keysSection";

	@ConfigSection(name = "Disk space", description = "How much of your disk Reel may use. When full, the oldest go first.", position = 4, closedByDefault = true)
	String storage = "storageSection";

	@ConfigSection(name = "Without an Anvil account", description = "Used only while you're not signed in to Anvil. Once you sign in, your settings on anvilosrs.com decide what's clipped and where clips go.", position = 5)
	String local = "localSection";

	@ConfigSection(name = "Advanced", description = "Rarely needed.", position = 6, closedByDefault = true)
	String advanced = "advancedSection";

	// ---- Going live ----

	@ConfigItem(keyName = "liveChatInGame", name = "Viewer chat in game", description = "While you're live, messages your viewers send on Anvil show in your chat box. Only you see them, and they're never recorded.", position = 1, section = live)
	default boolean liveChatInGame() { return true; }

	/** Retired: which chat viewers see is set on the site now. Kept (hidden) so the old value can be carried over once. */
	@ConfigItem(keyName = "liveClanChat", name = "Clan chat on public live", description = "Moved to anvilosrs.com.", hidden = true, section = live)
	default boolean liveClanChat() { return false; }

	// ---- Clips & OBS ----

	@ConfigItem(keyName = "obsPassword", name = "OBS password", description = "Lets Reel talk to OBS. In OBS: Tools, WebSocket Server Settings, Show Connect Info, then copy the password.", position = 1, section = obs, secret = true)
	default String obsPassword() { return ""; }

	@ConfigItem(keyName = "obsAdd", name = "Set up OBS for me", description = "Lets Reel turn on OBS's instant replay (the Replay Buffer) and make it long enough for clips. Reel never touches your scenes. Off: Reel asks before changing anything in OBS.", position = 2, section = obs)
	default boolean obsAdd() { return false; }

	@ConfigItem(keyName = "keepClips", name = "Move clips into Reel", description = "Moves each clip out of OBS's folder into Reel's own, so Reel can upload it and you keep a copy. Nothing else in OBS's folder is touched. Off: clips stay where OBS put them.", position = 3, section = obs)
	default boolean keepClips() { return true; }

	@ConfigItem(keyName = "obsPerWindow", name = "Clip only this window", description = "For playing on more than one client at once: each client clips only its own window. Needs the Source Record plugin in OBS. Signed in, this follows your Anvil settings.", position = 4, section = obs)
	default boolean obsPerWindow() { return false; }

	// ---- Hotkeys ----

	@ConfigItem(keyName = "clipKey", name = "Clip hotkey", description = "Saves the last few seconds as a clip.", position = 1, section = keys)
	default Keybind clipKey() { return Keybind.NOT_SET; }

	@ConfigItem(keyName = "brbKey", name = "Hide screen hotkey", description = "Hides your game from your recording and your viewers (they see Be right back) until you press it again. Handy for a bank PIN. Private messages are never recorded anyway.", position = 2, section = keys)
	default Keybind brbKey() { return Keybind.NOT_SET; }

	// ---- Disk space ----

	@Units(" GB")
	@Range(min = 1, max = 500)
	@ConfigItem(keyName = "clipCapGb", name = "Space for clips", description = "How much disk Reel's clips folder may use. Clips already uploaded go first, oldest first.", position = 1, section = storage)
	default int clipCapGb() { return 10; }

	@Units(" GB")
	@Range(min = 1, max = 50)
	@ConfigItem(keyName = "localCapGb", name = "Space for replays", description = "How much disk replays recorded on this PC may use. The oldest go first, and any over 14 days old.", position = 2, section = storage)
	default int localCapGb() { return 5; }

	// ---- Without an Anvil account ----

	@ConfigItem(keyName = "localRecord", name = "Record replays", description = "Records everything you play, all the time, as replays kept only on this PC. Off: only the moments you clip are kept (the seconds around each). Nothing is sent anywhere. Once you sign in, Reel asks before uploading any of them.", position = 1, section = local)
	default boolean localRecord() { return false; }

	@ConfigItem(keyName = "webhook", name = "Discord webhook URL", description = "Posts your OBS clips to a Discord channel. In Discord: Server Settings, Integrations, Webhooks, New Webhook, Copy Webhook URL, then paste it here.", position = 2, section = local, secret = true)
	default String webhook() { return ""; }

	@ConfigItem(keyName = "clipPbs", name = "Clip personal bests", description = "Saves a clip when you get a new personal best.", position = 3, section = local)
	default boolean clipPbs() { return true; }

	@ConfigItem(keyName = "clipRaids", name = "Clip raids", description = "Saves a clip when you finish a raid, wipe, or see a purple chest.", position = 4, section = local)
	default boolean clipRaids() { return true; }

	@ConfigItem(keyName = "clipDrops", name = "Clip drops", description = "Saves a clip for pets, new collection log slots, valuable drops and loot keys.", position = 5, section = local)
	default boolean clipDrops() { return true; }

	@Units("k")
	@Range(min = 0, max = 2_000_000)
	@ConfigItem(keyName = "minDropK", name = "Smallest drop to clip", description = "In thousands of gp: 1,000k is 1M. Cheaper drops aren't clipped. Signed in, Reel also uses it to save big drops at once.", position = 6, section = local)
	default int minDropK() { return 1_000; }

	@ConfigItem(keyName = "clipKills", name = "Clip every boss kill", description = "Saves a clip of every boss kill. Off by default: that's a lot of clips.", position = 7, section = local)
	default boolean clipKills() { return false; }

	@ConfigItem(keyName = "clipPks", name = "Clip player kills", description = "Saves a clip when you kill a player in the Wilderness or on a PvP world.", position = 8, section = local)
	default boolean clipPks() { return true; }

	@ConfigItem(keyName = "clipDeaths", name = "Clip deaths", description = "Saves a clip when you die.", position = 9, section = local)
	default boolean clipDeaths() { return false; }

	@ConfigItem(keyName = "clipLevels", name = "Clip level-ups and combat tasks", description = "Saves a clip when you level up or finish a combat task.", position = 10, section = local)
	default boolean clipLevels() { return false; }

	// ---- Advanced ----

	@ConfigItem(keyName = "obsHost", name = "OBS address", description = "Leave as localhost. Change it only if OBS listens on another address on this same PC. OBS on another computer won't work.", position = 1, section = advanced)
	default String obsHost() { return "localhost"; }

	@ConfigItem(keyName = "obsPort", name = "OBS port", description = "Leave as 4455 unless you changed it in OBS (Tools, WebSocket Server Settings).", position = 2, section = advanced)
	default int obsPort() { return 4455; }

	@Units(Units.SECONDS)
	@Range(min = 1, max = 30)
	@ConfigItem(keyName = "orderExpirySec", name = "Late clip cutoff", description = "Reel saves your own moments at once. When Anvil asks for a clip of something Reel didn't see itself, the request is skipped once it's this old, because OBS has moved past it.", position = 3, section = advanced)
	default int orderExpirySec() { return 5; }

	@Range(min = 0, max = 10_000)
	@ConfigItem(keyName = "clipKeep", name = "Clips to remember", description = "With clips left in OBS's folder: how many Reel remembers, to upload once you sign in. The files themselves are never touched.", position = 4, section = advanced)
	default int clipKeep() { return 100; }

	/** Smallest drop to clip, in gp (static: RuneLite's config proxy answers only @ConfigItem methods). */
	static long minDropGp(ReelConfig c) { return c.minDropK() * 1000L; }
}

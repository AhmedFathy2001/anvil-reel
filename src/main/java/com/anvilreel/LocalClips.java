package com.anvilreel;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.util.*;
import net.runelite.client.util.Filepath;

/**
 * Reel's OBS clips: each one Reel asked OBS to save, kept for upload while signed out (or when the site
 * had no room), and as the player's own copy after. With "Keep Reel's clips in Reel's folder" the file is
 * moved into {@code dir} and Reel owns it (cap and age apply to the file). Without, it stays in Reel's
 * OBS folder and only its entry is kept: Reel never deletes it.
 *
 * Kept: a clip waiting for upload stays until 14 days old (then a chat note). An uploaded one in Reel's
 * folder goes oldest first past the size cap, and at 14 days. Entries of clips left in Reel's OBS folder: at
 * most {@code maxEntries} waiting, the oldest leaving the list (the file untouched). A file the player
 * moved or deleted is dropped from the list without a word.
 */
class LocalClips {
	static final long MAX_AGE_MS = 14L * 86_400_000;

	static final class Clip {
		/** The file's name: in Reel's clips folder (moved), or in Reel's OBS folder. */
		String name;
		boolean moved, uploaded;
		/** Saved signed in: its owner (the site's id for the person, or the sign-in's token hash; null: signed out, waits for Upload), and the character it is of. */
		String owner, rsn, hash;
		long at, bytes;
		/** The moment's event as Moments made it (sent again, as backlog, to get the site's clip order), and its caption. */
		JsonObject event;
		String caption;
		/** Saved for a moment the site hasn't answered yet: not offered for backlog upload until it is let go (not kept across restarts). */
		transient boolean held;
	}

	final Filepath dir, list;
	/** Reel's OBS folder: where a clip not moved into {@code dir} stays. */
	volatile Filepath obs;
	final Gson gson;
	volatile long capBytes;
	volatile int maxEntries;
	final List<Clip> clips = new ArrayList<>();

	LocalClips(Filepath dir, Gson gson, long capBytes, int maxEntries) {
		this.dir = dir;
		this.list = dir.join("clips.json");
		this.gson = gson;
		this.capBytes = capBytes;
		this.maxEntries = maxEntries;
		try (var r = list.openReader()) {
			var a = gson.fromJson(r, Clip[].class);
			if (a != null) for (var c : a) if (c != null && c.name != null) clips.add(c);
		} catch (IOException | RuntimeException e) {
			// None yet, or unreadable: start empty.
		}
	}

	/**
	 * A clip OBS just saved at {@code src} (the one path it named): moved into Reel's folder when {@code take},
	 * else listed where it is. Returns the file to read it from now.
	 */
	synchronized Clip add(Filepath src, boolean take, JsonObject event, String caption, boolean uploaded, long now) {
		var c = new Clip();
		c.event = event;
		c.caption = caption;
		c.uploaded = uploaded;
		c.at = now;
		c.name = src.getFileName();
		try {
			c.bytes = src.size();
			if (take) {
				dir.createDirectories();
				c.name = now + "-" + src.getFileName();
				move(src, dir.join(c.name));
				c.moved = true;
			}
		} catch (IOException | RuntimeException e) {
			// Couldn't move it: it stays in OBS's folder, listed there.
		}
		clips.add(c);
		evict(now, null);
		return c;
	}

	/** A rename on the same drive; else a copy, checked whole, then the original deleted. */
	static void move(Filepath from, Filepath to) throws IOException {
		try {
			from.moveTo(to, StandardCopyOption.ATOMIC_MOVE);
		} catch (IOException e) {
			from.copyTo(to);
			if (to.size() != from.size()) {
				to.deleteIfExists();
				throw new IOException("copy short");
			}
			from.delete();
		}
	}

	/** Its file, or null when it's gone (or no longer a plain file inside OBS's folder). */
	Filepath file(Clip c) {
		try {
			return c.moved ? dir.join(c.name) : obs == null || c.name == null ? null : obs.join(c.name);
		} catch (RuntimeException e) {
			return null;
		}
	}

	/** Waiting for upload, oldest first; a file gone (moved or deleted by the player) leaves the list quietly. */
	synchronized List<Clip> waiting() {
		clips.removeIf(c -> file(c) == null || !file(c).isFile());
		save();
		var out = new ArrayList<Clip>();
		for (var c : clips) if (!c.uploaded && !c.held) out.add(c);
		out.sort(Comparator.comparingLong(c -> c.at));
		return out;
	}

	/** Taken by the site: a clip left in OBS's folder leaves the list; one in Reel's folder stays, as the player's copy. */
	synchronized void uploaded(Clip c) {
		c.uploaded = true;
		if (!c.moved) clips.remove(c);
		save();
	}

	synchronized void forget(Clip c) {
		clips.remove(c);
		if (c.moved) try {
			dir.join(c.name).deleteIfExists();
		} catch (IOException e) {
		}
		save();
	}

	/** The cap and the age (see the class). {@code note}: told each waiting clip the age took. */
	synchronized void evict(long now, java.util.function.Consumer<Clip> note) {
		clips.sort(Comparator.comparingLong(c -> c.at));
		for (var c : new ArrayList<>(clips)) if (now - c.at > MAX_AGE_MS) {
			if (!c.uploaded && note != null) note.accept(c);
			forget(c);
		}
		long held = 0;
		for (var c : clips) if (c.moved) held += c.bytes;
		for (var c : new ArrayList<>(clips)) {
			if (held <= capBytes) break;
			if (c.moved && c.uploaded) {
				forget(c);
				held -= c.bytes;
			}
		}
		// Anything else in Reel's clips folder (an older build's, a crash's): gone at 14 days, or first when over the cap.
		var names = new HashSet<String>();
		for (var c : clips) if (c.moved) names.add(c.name);
		try (var w = dir.isDirectory() ? dir.walk(3) : java.util.stream.Stream.<Filepath>empty()) {
			for (var f : (Iterable<Filepath>) w::iterator) {
				var n = f.getFileName();
				if (!f.isFile() || n.startsWith("clips.json") || f.getParent().equals(dir) && names.contains(n)) continue;
				if (now - f.getLastModifiedTime().toMillis() > MAX_AGE_MS || held > capBytes) {
					f.deleteIfExists();
				}
			}
		} catch (IOException | RuntimeException e) {
		}
		int listed = 0;
		for (var c : clips) if (!c.moved && !c.uploaded) listed++;
		for (var c : new ArrayList<>(clips)) {
			if (listed <= maxEntries) break;
			if (!c.moved && !c.uploaded) {
				clips.remove(c);
				listed--;
			}
		}
		save();
	}

	synchronized long bytes() { return clips.stream().filter(c -> c.moved).mapToLong(c -> c.bytes).sum(); }

	/** Written whole or not at all. */
	synchronized void save() {
		try {
			dir.createDirectories();
			var part = dir.join("clips.json.part");
			part.write(gson.toJson(clips).getBytes(StandardCharsets.UTF_8));
			part.moveTo(list, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException | RuntimeException e) {
		}
	}
}

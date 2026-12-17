package com.anvilreel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Collectors;
import net.runelite.client.util.Filepath;

/**
 * Not signed in: the session's v2 chunks on this PC, to upload once the player signs in (or delete).
 * Exactly what an upload would have been (the same tape, so the same privacy: no private messages,
 * nothing typed, World Hider, Hide screen), never sent anywhere until the player chooses to.
 *
 * pending/s<recAt>/: who.txt (the character's name and account hash), each chunk as
 * "<seq>.<last>.<raid>_<from>_<to>.tape" (written as .part, then renamed: a crash leaves no half file),
 * and the images and settings its chunks name, once a session, as img-<hash>.png and rl-<hash>.json.
 * Kept under a size cap and for 14 days, the oldest chunk going first.
 */
class LocalTapes {
	static final long MAX_AGE_MS = 14L * 86_400_000;
	static final Pattern CHUNK = Pattern.compile("^(\\d+)\\.([01])\\.([a-z-]*)_(\\d+)_(\\d+)\\.tape$");
	static final Pattern SESSION = Pattern.compile("^s(\\d+)$");

	final Filepath root;
	volatile long capBytes;

	LocalTapes(Filepath root, long capBytes) {
		this.root = root;
		this.capBytes = capBytes;
	}

	/** One chunk on disk; its token is the session's ("s<recAt>.<seq>.<last>.<raid>"). */
	static final class Chunk {
		final Filepath file;
		final long recAt, from, to, bytes;
		final int seq;
		final boolean last;
		final String raid;

		Chunk(Filepath file, long recAt, Matcher m, long bytes) {
			this.file = file;
			this.recAt = recAt;
			seq = Integer.parseInt(m.group(1));
			last = "1".equals(m.group(2));
			raid = m.group(3);
			from = Long.parseLong(m.group(4));
			to = Long.parseLong(m.group(5));
			this.bytes = bytes;
		}

		String token(boolean end) { return "s" + recAt + "." + seq + "." + (last || end ? 1 : 0) + "." + raid; }
	}

	Filepath dir(long recAt) { return root.join("s" + recAt); }

	/**
	 * A chunk of the session started at recAt, with what it names that the folder doesn't hold yet. Then
	 * the cap and age. False when it couldn't be written (a full disk): the caller stops recording here.
	 */
	synchronized boolean write(long recAt, int seq, boolean last, String raid, long from, long to, String rsn, String accountHash, byte[] gz, Map<String, byte[]> imgs, Map<String, byte[]> rls, long now) {
		try {
			var d = dir(recAt);
			d.createDirectories();
			var who = d.join("who.txt");
			if (!who.exists()) who.write((rsn == null ? "" : rsn) + "\n" + (accountHash == null ? "" : accountHash) + "\n");
			for (var e : imgs.entrySet()) put(d.join("img-" + e.getKey() + ".png"), e.getValue());
			for (var e : rls.entrySet()) put(d.join("rl-" + e.getKey() + ".json"), e.getValue());
			put(d.join(seq + "." + (last ? 1 : 0) + "." + (raid == null ? "" : raid) + "_" + from + "_" + to + ".tape"), gz);
		} catch (IOException | RuntimeException e) {
			return false;
		}
		evict(now);
		return true;
	}

	/** Written whole or not at all. */
	static void put(Filepath f, byte[] b) throws IOException {
		if (f.exists()) return;
		var part = f.getParent().join(f.getFileName() + ".part");
		part.write(b);
		part.moveTo(f);
	}

	/** Every chunk held, oldest session first, then by seq. Half-written files (a crash) are removed. */
	synchronized List<Chunk> chunks() {
		var out = new ArrayList<Chunk>();
		if (!root.isDirectory()) return out;
		try (var s = root.walk(2)) {
			for (var f : (Iterable<Filepath>) s::iterator) {
				if (!f.isFile()) continue;
				if (f.getFileName().endsWith(".part")) {
					f.deleteIfExists();
					continue;
				}
				var sm = SESSION.matcher(f.getParent().getFileName());
				var cm = CHUNK.matcher(f.getFileName());
				if (sm.matches() && cm.matches()) out.add(new Chunk(f, Long.parseLong(sm.group(1)), cm, f.size()));
			}
		} catch (IOException | RuntimeException e) {
			// What could be read.
		}
		out.sort(Comparator.<Chunk>comparingLong(c -> c.recAt).thenComparingInt(c -> c.seq));
		return out;
	}

	/** Bytes on disk, chunks and the images and settings beside them. */
	synchronized long bytes() {
		long n = 0;
		if (!root.isDirectory()) return 0;
		try (var s = root.walk(2)) {
			for (var f : (Iterable<Filepath>) s::iterator) if (f.isFile()) n += f.size();
		} catch (IOException | RuntimeException e) {
		}
		return n;
	}

	/** Hours held (each chunk's own span). */
	double hours() { return chunks().stream().mapToLong(c -> Math.max(0, c.to - c.from)).sum() / 3_600_000.0; }

	/** Past 14 days, or over the cap, the oldest chunks go; a session left with none goes whole. */
	synchronized void evict(long now) {
		var all = chunks();
		long total = bytes();
		for (var c : all) {
			if (now - c.to <= MAX_AGE_MS && total <= capBytes) break;
			try {
				c.file.deleteIfExists();
				total -= c.bytes;
			} catch (IOException e) {
			}
		}
		// Sessions with no chunk left: their assets and who.txt too.
		var held = chunks().stream().map(c -> c.recAt).collect(Collectors.toSet());
		for (var d : sessions()) if (!held.contains(d)) {
			try {
				dir(d).deleteRecursively();
			} catch (IOException e) {
			}
		}
	}

	synchronized List<Long> sessions() {
		var out = new ArrayList<Long>();
		if (!root.isDirectory()) return out;
		try (var s = root.walk(1)) {
			for (var f : (Iterable<Filepath>) s::iterator) {
				var m = SESSION.matcher(f.getFileName());
				if (f.isDirectory() && m.matches()) out.add(Long.parseLong(m.group(1)));
			}
		} catch (IOException | RuntimeException e) {
		}
		Collections.sort(out);
		return out;
	}

	/** The character a session recorded: [name, account hash]. */
	String[] who(long recAt) {
		try {
			var l = new String(read(dir(recAt).join("who.txt")), StandardCharsets.UTF_8).split("\n", -1);
			return new String[]{l[0], l.length > 1 ? l[1] : ""};
		} catch (IOException | RuntimeException e) {
			return new String[]{"", ""};
		}
	}

	/** An image or settings value a session's chunks name, null when not held. */
	byte[] asset(long recAt, String kind, String hash) {
		if (!hash.matches("[0-9a-f]{64}")) return null;
		try {
			return read(dir(recAt).join(("img".equals(kind) ? "img-" : "rl-") + hash + ("img".equals(kind) ? ".png" : ".json")));
		} catch (IOException e) {
			return null;
		}
	}

	static byte[] read(Filepath f) throws IOException {
		try (var in = f.openInputStream()) {
			return in.readAllBytes();
		}
	}

	/** Whether this is the last chunk the session holds (sent as its last: one that crashed never said so). */
	static boolean lastHeld(List<Chunk> all, Chunk c) { return all.stream().noneMatch(o -> o.recAt == c.recAt && o.seq > c.seq); }

	synchronized void deleteAll() {
		try {
			if (root.isDirectory()) root.deleteRecursively();
		} catch (IOException e) {
		}
	}
}

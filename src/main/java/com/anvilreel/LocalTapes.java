package com.anvilreel;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Collectors;
import java.util.zip.*;
import net.runelite.client.util.Filepath;

/**
 * Not signed in: the session's v2 chunks on this PC, to upload once the player signs in (or delete).
 * Exactly what an upload would have been (the same tape, so the same privacy: no private messages,
 * nothing typed, World Hider, Hide screen), never sent anywhere until the player chooses to.
 *
 * pending/s<recAt>/: who.txt (the character's name and account hash), signedin.txt when recorded signed in (its
 * owner: the site's id for the person, or a hash of the sign-in's token when the site didn't send one; only that person,
 * playing that account, sends it by itself; the rest wait for Upload), each chunk as
 * "<seq>.<last>.<raid>_<from>_<to>.tape" (written as .part, then renamed: a crash leaves no half file),
 * and the images and settings its chunks name, once a session, as img-<hash>.png and rl-<hash>.json.
 * Kept under a size cap and for 14 days, the oldest chunk going first.
 */
class LocalTapes {
	static final long MAX_AGE_MS = 14L * 86_400_000;
	static final Pattern CHUNK = Pattern.compile("^(\\d+)\\.([01])\\.([a-z-]*)_(\\d+)_(\\d+)\\.tape$");
	static final Pattern SESSION = Pattern.compile("^s(\\d+)$");
	static final String AUTO = "signedin.txt";
	static final Pattern ASSET = Pattern.compile("^(img-[0-9a-f]{64}\\.png|rl-[0-9a-f]{64}\\.json)$");

	final Filepath root;
	volatile long capBytes;

	LocalTapes(Filepath root, long capBytes) {
		this.root = root;
		this.capBytes = capBytes;
	}

	/**
	 * Signed out without Record replays: the window kept around each moment, as the site cuts a clip's replay (25 s
	 * before, 5 s after), saved once its after has passed. Moments close together share one; one running long is saved
	 * in parts, so the tape's last minute still holds it.
	 */
	static final class Window {
		static final long BEFORE = 25_000, AFTER = 5_000, LONGEST = 45_000;
		long from, to, done;

		void add(long at) {
			if (at + AFTER <= done) return;
			if (to == 0) from = Math.max(at - BEFORE, done + 1);
			to = Math.max(to, at + AFTER);
		}

		/** The part to save now ({from, to}), or null. */
		long[] due(long now) {
			if (to == 0 || now < to + 700 && now - from < LONGEST) return null;
			long end = Math.min(to, now);
			var out = new long[]{from, end};
			done = end;
			from = end + 1;
			if (end == to) to = 0;
			return out;
		}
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
		return write(recAt, seq, last, raid, from, to, rsn, accountHash, gz, imgs, rls, now, null);
	}

	/** owner: the Anvil sign-in that recorded it signed in (null: signed out), marked before its first chunk lands. */
	synchronized boolean write(long recAt, int seq, boolean last, String raid, long from, long to, String rsn, String accountHash, byte[] gz, Map<String, byte[]> imgs, Map<String, byte[]> rls, long now, String owner) {
		try {
			var d = dir(recAt);
			d.createDirectories();
			if (owner != null) put(d.join(AUTO), owner.getBytes(StandardCharsets.UTF_8));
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

	/** Each recording held, oldest first: {recAt, ms recorded}. */
	List<long[]> recordings() {
		var span = new TreeMap<Long, Long>();
		for (var c : chunks()) span.merge(c.recAt, Math.max(0, c.to - c.from), Long::sum);
		var out = new ArrayList<long[]>();
		span.forEach((k, v) -> out.add(new long[]{k, v}));
		return out;
	}

	/**
	 * A recording as one .anvilreel file: a plain ZIP, every entry stored (the chunks are gzip already), its folder's
	 * who.txt, chunks and assets under "s<recAt>/" by their own names, nothing else. Returns the chunks written.
	 * A file evicted meanwhile is left out; no lock is held, so recording carries on.
	 */
	int export(long recAt, OutputStream out) throws IOException {
		var files = new ArrayList<Filepath>();
		try (var s = dir(recAt).walk(1)) {
			s.filter(f -> f.isFile() && ("who.txt".equals(f.getFileName()) || CHUNK.matcher(f.getFileName()).matches() || ASSET.matcher(f.getFileName()).matches())).forEach(files::add);
		}
		files.sort(Comparator.comparing(Filepath::getFileName));
		int n = 0;
		var z = new ZipOutputStream(out);
		z.setMethod(ZipOutputStream.STORED);
		for (var f : files) {
			byte[] b;
			try {
				b = read(f);
			} catch (IOException e) {
				continue;
			}
			var e = new ZipEntry("s" + recAt + "/" + f.getFileName());
			var crc = new CRC32();
			crc.update(b);
			e.setSize(b.length);
			e.setCompressedSize(b.length);
			e.setCrc(crc.getValue());
			e.setTime(recAt);
			z.putNextEntry(e);
			z.write(b);
			z.closeEntry();
			if (f.getFileName().endsWith(".tape")) n++;
		}
		z.finish();
		return n;
	}

	/** "<character> <yyyy-MM-dd HH-mm>.anvilreel", safe on every OS. */
	static String fileName(String rsn, long recAt, ZoneId zone) {
		var n = (rsn == null ? "" : rsn.replace('\u00a0', ' ')).replaceAll("[^A-Za-z0-9 _-]", "").trim();
		return (n.isEmpty() ? "Recording" : n) + " " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm").format(Instant.ofEpochMilli(recAt).atZone(zone)) + ".anvilreel";
	}

	/** The Anvil sign-in that recorded it signed in, or null (signed out, a moment, a folder from before). */
	String owner(long recAt) {
		try {
			return new String(read(dir(recAt).join(AUTO)), StandardCharsets.UTF_8).trim();
		} catch (IOException | RuntimeException e) {
			return null;
		}
	}

	synchronized void delete(long recAt) {
		try {
			dir(recAt).deleteRecursively();
		} catch (IOException e) {
		}
	}

	synchronized void deleteAll() {
		try {
			if (root.isDirectory()) root.deleteRecursively();
		} catch (IOException e) {
		}
	}
}

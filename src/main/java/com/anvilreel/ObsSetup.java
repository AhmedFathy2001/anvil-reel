package com.anvilreel;

/**
 * OBS clips, set up step by step (Reel's panel card and the site's /reel/obs walk the same steps;
 * the site's lib/reelObs words them the same). Pure: ObsClips says where OBS stands, this says what
 * that means for each step and what to fix, in plain words.
 */
final class ObsSetup {
	/** In order: each state means every step before it is done. {@link #wire} is the site's name. */
	enum State {
		UNREACHABLE("unreachable"), BAD_PASSWORD("badPassword"), NO_BUFFER("noBuffer"), BAD_FOLDER("badFolder"), READY("ready");

		final String wire;

		State(String wire) { this.wire = wire; }
	}

	static final String[][] STEPS = {
		{"Open OBS", "Open OBS, then let Reel talk to it: in OBS click Tools, WebSocket Server Settings, and tick Enable WebSocket server."},
		{"Let Reel talk to OBS", "Paste OBS's password below. In OBS: Tools, WebSocket Server Settings, Show Connect Info, then copy the password."},
		{"Turn on OBS's instant replay", "Press Let Reel set it up below. Reel turns on OBS's instant replay and makes it long enough for clips."},
		{"Choose where clips are saved", "Pick a folder just for clips in OBS: Settings, Output, Recording Path, for example Videos/OBS. A whole drive or your home folder won't do."},
	};

	/** Each step's problem, short (the panel's row; the step's full fix is its tooltip). */
	static final String[] PROBLEMS = {"Open OBS. Then in OBS: Tools, WebSocket Server Settings, tick Enable", "Paste OBS's password below", "Press Let Reel set it up", "Pick a folder just for clips in OBS"};

	enum Mark { DONE, NOW, TODO }

	/** Each step's mark for this state. */
	static Mark[] marks(State s) {
		var out = new Mark[STEPS.length];
		for (int i = 0; i < out.length; i++) out[i] = i < s.ordinal() ? Mark.DONE : i == s.ordinal() ? Mark.NOW : Mark.TODO;
		return out;
	}

	/** The one line: what to do next, or "OBS is ready: clips keep the last 30 s". */
	static String line(State s, int bufferSec) {
		if (s == State.READY) return "OBS is ready" + (bufferSec > 0 ? ": clips keep the last " + bufferSec + " s" : "");
		return STEPS[s.ordinal()][1];
	}

	/** The replay buffer to ask for: the longest clip Reel saves (before and after the moment), at least 30 s, at most 120 s. */
	static int bufferFor(int clipSec) { return Math.max(30, Math.min(120, clipSec)); }

	/** Said once in chat when OBS stops working mid-session (ready, then not), and again only after it's back. */
	static String broke(State was, State now) { return was == State.READY && now != State.READY ? "OBS clips stopped. " + line(now, 0) : null; }
}

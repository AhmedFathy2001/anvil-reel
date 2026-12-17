package com.anvilreel;

import com.google.gson.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import lombok.extern.slf4j.Slf4j;
import okhttp3.*;

/**
 * The site's push socket, listen only: this character's clip orders ({"t":"clips"}) and {"t":"me"}
 * (settings moved). Down, nothing breaks: Reel's own events still get their clips in the reply.
 */
@Slf4j
class PushSocket extends WebSocketListener {
	static final long FIRST_RETRY_MS = 2_000, MAX_RETRY_MS = 60_000;
	final ReelApi api;
	final ScheduledExecutorService exec;
	final Consumer<JsonObject> onMessage;
	volatile WebSocket socket;
	volatile boolean wanted, live;
	int failures, hostFails;
	ScheduledFuture<?> pending;

	PushSocket(ReelApi api, ScheduledExecutorService exec, Consumer<JsonObject> onMessage) {
		this.api = api;
		this.exec = exec;
		this.onMessage = onMessage;
	}

	/** Connect (and stay connected) or close. Same state again is a no-op. */
	synchronized void want(boolean on) {
		if (on == wanted && (!on || socket != null || pending != null)) return;
		wanted = on;
		failures = 0;
		close();
		if (on) retryIn(0);
	}

	/** A new character: a new ticket. */
	synchronized void renew() {
		if (!wanted) return;
		close();
		retryIn(0);
	}

	synchronized void close() {
		live = false;
		pending = Util.cancel(pending);
		if (socket != null) socket.close(1000, null);
		socket = null;
	}

	synchronized void retryIn(long ms) {
		if (!wanted || pending != null) return;
		try {
			pending = exec.schedule(this::connect, ms, TimeUnit.MILLISECONDS);
		} catch (RejectedExecutionException e) {
			// shutting down
		}
	}

	synchronized void connect() {
		pending = null;
		if (!wanted || socket != null) return;
		try {
			socket = api.openPush(this);
		} catch (RuntimeException e) {
			socket = null;
		}
		if (socket == null) retryIn(Util.backoffMs(++failures, FIRST_RETRY_MS, MAX_RETRY_MS, Math.random()));
	}

	@Override
	public void onMessage(WebSocket ws, String text) {
		JsonObject m;
		try {
			m = new JsonParser().parse(text).getAsJsonObject();
		} catch (RuntimeException e) {
			return;
		}
		if (ws != socket) return;
		if ("hello".equals(Util.str(m, "t"))) {
			synchronized (this) {
				failures = 0;
				hostFails = 0;
			}
			live = true;
		}
		onMessage.accept(m);
	}

	@Override
	public void onClosing(WebSocket ws, int code, String reason) {
		ws.close(1000, null);
		dropped(ws, false);
	}

	@Override
	public void onFailure(WebSocket ws, Throwable t, Response r) { dropped(ws, r == null); }

	synchronized void dropped(WebSocket ws, boolean unreachable) {
		if (ws != socket) return;
		socket = null;
		live = false;
		// Three times unable to reach the push host at all: the site's own address for this session.
		if (unreachable && api.pushHost != null && !api.pushViaSite && ++hostFails >= 3) api.pushViaSite = true;
		retryIn(Util.backoffMs(++failures, FIRST_RETRY_MS, MAX_RETRY_MS, Math.random()));
	}
}

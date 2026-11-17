package academy.ghidra;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import ghidra.util.Msg;

/**
 * Keeps the connection to the academy: a WebSocket to {@code ws/ghidra/},
 * authenticated with the CLI's token, reconnected with backoff when it drops.
 * Requests from the server are answered by {@link Commands}, one at a time,
 * off the socket's thread. The protocol is described in protocol.md.
 */
public final class AcademyClient {

	public static final String VERSION = "0.1.0";
	/** Close code the server uses for a missing, invalid or revoked token. */
	static final int CLOSE_UNAUTHORISED = 4401;
	static final long PING_SECONDS = 30;
	static final long MAX_BACKOFF_SECONDS = 60;

	public enum State { SIGNED_OUT, CONNECTING, CONNECTED, DISCONNECTED, STOPPED }

	public interface Listener {
		/** Called on a background thread whenever the state changes. */
		void stateChanged(State state, String detail);
	}

	private final Commands commands;
	private final Listener listener;
	private final String ghidraVersion;
	private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
	private final ScheduledExecutorService timers = Executors.newSingleThreadScheduledExecutor(daemon("academy-timers"));
	private final ExecutorService work = Executors.newSingleThreadExecutor(daemon("academy-requests"));

	private volatile WebSocket socket;
	private volatile State state = State.DISCONNECTED;
	private volatile String detail = "";
	private volatile String username;
	private volatile boolean running;
	private ScheduledFuture<?> pinger;
	private long backoff = 2;

	public AcademyClient(ProgramHost host, Listener listener, String ghidraVersion) {
		this.commands = new Commands(host);
		this.listener = listener;
		this.ghidraVersion = ghidraVersion;
	}

	public State state() {
		return state;
	}

	public String detail() {
		return detail;
	}

	public String username() {
		return username;
	}

	/** Connects, and keeps reconnecting until stop(). */
	public synchronized void start() {
		running = true;
		backoff = 2;
		connect();
	}

	public synchronized void stop() {
		running = false;
		if (pinger != null) {
			pinger.cancel(false);
		}
		WebSocket ws = socket;
		socket = null;
		if (ws != null) {
			ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye");
		}
		setState(State.STOPPED, "Disconnected.");
	}

	/** Shuts the client down for good (plugin disposed, script finished). */
	public void close() {
		stop();
		timers.shutdownNow();
		work.shutdownNow();
	}

	/** Whether program is one of the binaries the academy published. */
	public boolean isCourseBinary(ghidra.program.model.listing.Program program) {
		return commands.isCourseBinary(program);
	}

	/** Tells the server what the learner now has open. */
	public void programChanged() {
		JsonObject msg = new JsonObject();
		msg.addProperty("type", "program");
		msg.add("program", commands.programSummary());
		send(msg);
	}

	private synchronized void connect() {
		if (!running) {
			return;
		}
		AcademyConfig config;
		try {
			config = AcademyConfig.load();
		}
		catch (Exception e) {
			setState(State.SIGNED_OUT, "Couldn't read the academy config: " + e.getMessage());
			return;
		}
		if (!config.signedIn()) {
			setState(State.SIGNED_OUT, "Not signed in. Run `academy login` in a terminal, then Academy > Connect.");
			return;
		}
		setState(State.CONNECTING, "Connecting to " + config.apiUrl + "...");
		http.newWebSocketBuilder()
				.header("Authorization", "Bearer " + config.token)
				.connectTimeout(Duration.ofSeconds(15))
				.buildAsync(config.socketUri(), new SocketListener())
				.whenComplete((ws, error) -> {
					if (error != null) {
						retry("Couldn't reach " + config.apiUrl + ": " + rootMessage(error));
					}
				});
	}

	private synchronized void retry(String why) {
		socket = null;
		if (pinger != null) {
			pinger.cancel(false);
		}
		if (!running) {
			return;
		}
		long wait = backoff;
		backoff = Math.min(backoff * 2, MAX_BACKOFF_SECONDS);
		setState(State.DISCONNECTED, why + " Retrying in " + wait + "s.");
		timers.schedule(this::connect, wait, TimeUnit.SECONDS);
	}

	private void setState(State s, String why) {
		state = s;
		detail = why;
		try {
			listener.stateChanged(s, why);
		}
		catch (Exception e) {
			Msg.error(this, "Academy status listener failed", e);
		}
	}

	private void send(JsonObject message) {
		WebSocket ws = socket;
		if (ws == null) {
			return;
		}
		// sendText must not overlap with another send on the same socket.
		synchronized (ws) {
			try {
				ws.sendText(message.toString(), true).join();
			}
			catch (Exception e) {
				Msg.warn(this, "Academy: send failed: " + rootMessage(e));
			}
		}
	}

	private void onMessage(WebSocket ws, String text) {
		JsonObject msg;
		try {
			msg = JsonParser.parseString(text).getAsJsonObject();
		}
		catch (Exception e) {
			return;
		}
		String type = msg.has("type") ? msg.get("type").getAsString() : "";
		switch (type) {
			case "welcome" -> {
				List<String> hashes = new ArrayList<>();
				if (msg.has("course_binaries")) {
					msg.getAsJsonArray("course_binaries").forEach(h -> hashes.add(h.getAsString()));
				}
				commands.setCourseBinaries(hashes);
				username = msg.has("username") ? msg.get("username").getAsString() : null;
				synchronized (this) {
					backoff = 2;
				}
				setState(State.CONNECTED, "Connected as " + username + ".");
				programChanged();
			}
			case "request" -> work.submit(() -> answer(msg));
			default -> {
				// pong, and anything a newer server sends that this version doesn't use.
			}
		}
	}

	private void answer(JsonObject request) {
		JsonObject reply = new JsonObject();
		reply.addProperty("type", "response");
		reply.add("id", request.get("id"));
		try {
			String command = request.get("command").getAsString();
			JsonObject args = request.has("args") && request.get("args").isJsonObject()
					? request.getAsJsonObject("args") : new JsonObject();
			JsonElement result = commands.handle(command, args);
			reply.addProperty("ok", true);
			reply.add("result", result);
		}
		catch (Commands.CommandException e) {
			reply.addProperty("ok", false);
			reply.add("error", error(e.code, e.getMessage()));
		}
		catch (Exception e) {
			Msg.error(this, "Academy request failed", e);
			reply.addProperty("ok", false);
			reply.add("error", error("internal", "The plugin hit an error: " + e.getClass().getSimpleName()));
		}
		send(reply);
	}

	private static JsonObject error(String code, String message) {
		JsonObject e = new JsonObject();
		e.addProperty("code", code);
		e.addProperty("message", message);
		return e;
	}

	private final class SocketListener implements WebSocket.Listener {
		private final StringBuilder partial = new StringBuilder();

		@Override
		public void onOpen(WebSocket ws) {
			socket = ws;
			JsonObject hello = new JsonObject();
			hello.addProperty("type", "hello");
			hello.addProperty("plugin", VERSION);
			hello.addProperty("ghidra", ghidraVersion);
			// The course-binary list arrives in the welcome; until then, say nothing
			// about the open program.
			hello.add("program", null);
			send(hello);
			synchronized (AcademyClient.this) {
				pinger = timers.scheduleAtFixedRate(() -> {
					JsonObject ping = new JsonObject();
					ping.addProperty("type", "ping");
					send(ping);
				}, PING_SECONDS, PING_SECONDS, TimeUnit.SECONDS);
			}
			ws.request(1);
		}

		@Override
		public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
			partial.append(data);
			if (last) {
				String text = partial.toString();
				partial.setLength(0);
				onMessage(ws, text);
			}
			ws.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onBinary(WebSocket ws, ByteBuffer data, boolean last) {
			ws.request(1);
			return null;
		}

		@Override
		public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
			if (code == CLOSE_UNAUTHORISED) {
				synchronized (AcademyClient.this) {
					running = false;
					socket = null;
					if (pinger != null) {
						pinger.cancel(false);
					}
				}
				setState(State.SIGNED_OUT,
					"The academy didn't accept your login. Run `academy login` again, then Academy > Connect.");
			}
			else if (running) {
				retry("Connection closed (" + code + ").");
			}
			return CompletableFuture.completedFuture(null);
		}

		@Override
		public void onError(WebSocket ws, Throwable error) {
			retry("Connection lost: " + rootMessage(error) + ".");
		}
	}

	private static String rootMessage(Throwable t) {
		while (t.getCause() != null) {
			t = t.getCause();
		}
		return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
	}

	private static java.util.concurrent.ThreadFactory daemon(String name) {
		return r -> {
			Thread t = new Thread(r, name);
			t.setDaemon(true);
			return t;
		};
	}
}

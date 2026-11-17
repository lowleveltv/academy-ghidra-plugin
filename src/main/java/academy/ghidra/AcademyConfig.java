package academy.ghidra;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/**
 * The academy CLI's config file, which holds the API URL and the bearer token
 * from {@code academy login}. The plugin reads the same file, so one login
 * covers both.
 *
 * <p>Where it lives follows Go's {@code os.UserConfigDir}, as the CLI does:
 * {@code $XDG_CONFIG_HOME} or {@code ~/.config} on Linux,
 * {@code ~/Library/Application Support} on macOS, {@code %APPDATA%} on
 * Windows, each followed by {@code academy/config.json}. {@code ACADEMY_CONFIG}
 * overrides the path and {@code ACADEMY_API_URL} the server, as in the CLI.
 */
public final class AcademyConfig {

	public static final String DEFAULT_API_URL = "https://api.lowlevel.academy";

	public final Path path;
	public final String apiUrl;
	public final String token;
	public final String username;

	private AcademyConfig(Path path, String apiUrl, String token, String username) {
		this.path = path;
		this.apiUrl = apiUrl;
		this.token = token;
		this.username = username;
	}

	/** Reads the config; a missing file gives a config with no token. */
	public static AcademyConfig load() throws IOException {
		Path path = configPath();
		String apiUrl = null;
		String token = null;
		String username = null;
		if (Files.isRegularFile(path)) {
			JsonObject json = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
			apiUrl = string(json, "api_url");
			token = string(json, "token");
			username = string(json, "username");
		}
		String env = System.getenv("ACADEMY_API_URL");
		if (env != null && !env.isBlank()) {
			apiUrl = env;
		}
		if (apiUrl == null || apiUrl.isBlank()) {
			apiUrl = DEFAULT_API_URL;
		}
		return new AcademyConfig(path, apiUrl.replaceAll("/+$", ""), token, username);
	}

	public boolean signedIn() {
		return token != null && !token.isBlank();
	}

	/** The plugin's socket: the API URL with ws(s) in place of http(s). */
	public URI socketUri() {
		String base = apiUrl.replaceFirst("^https://", "wss://").replaceFirst("^http://", "ws://");
		return URI.create(base + "/ws/ghidra/");
	}

	static Path configPath() {
		String override = System.getenv("ACADEMY_CONFIG");
		if (override != null && !override.isBlank()) {
			return Path.of(override);
		}
		String os = System.getProperty("os.name", "").toLowerCase();
		String home = System.getProperty("user.home");
		Path dir;
		if (os.contains("win")) {
			String appData = System.getenv("APPDATA");
			dir = appData != null ? Path.of(appData) : Path.of(home, "AppData", "Roaming");
		}
		else if (os.contains("mac")) {
			dir = Path.of(home, "Library", "Application Support");
		}
		else {
			String xdg = System.getenv("XDG_CONFIG_HOME");
			dir = xdg != null && !xdg.isBlank() ? Path.of(xdg) : Path.of(home, ".config");
		}
		return dir.resolve("academy").resolve("config.json");
	}

	private static String string(JsonObject json, String key) {
		return json.has(key) && json.get(key).isJsonPrimitive() ? json.get(key).getAsString() : null;
	}
}

package net.dec4234.gravel.mcp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Starts and stops the dev Minecraft client through `gradlew runClient`. The client can run in the Gravel project, or
 * in the project of a different mod: then Gravel is added to that game with -Dfabric.addMods, through a Gradle init
 * script, so the mod project needs no changes.
 * <p>
 * The Gravel project builds one mod jar for each Minecraft version in stonecutter.properties.toml (Stonecutter
 * projects such as :1.21.1 and :26.3). A launch picks one of these versions.
 */
final class MinecraftLauncher {
	private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase().contains("win");

	/** What to launch. Null and false fields use the defaults. */
	record Options(String world, boolean music, Path projectDir, boolean rebuild, String minecraftVersion) {
		Options(String world, boolean music, Path projectDir, boolean rebuild) {
			this(world, music, projectDir, rebuild, null);
		}
	}

	/** The singleplayer world or the server to open on start. Both null: the title screen. */
	record Target(String world, String server) {
		static final Target NONE = new Target(null, null);

		boolean isNone() {
			return world == null && server == null;
		}

		String describe() {
			return world != null ? "world '" + world + "'" : "server '" + server + "'";
		}
	}

	private final Path gravelDir;
	private final Path logFile;
	private final BridgeClient bridge;
	private Process process;
	private Process buildProcess;
	/** The project of the last launch. Used when a launch gives no project_dir. */
	private Path activeProject;
	/** The Minecraft version of the last launch, or null before the first launch (then the default version). */
	private String activeVersion;
	/** The last world or server the game was in, so that rebuild can join it again. */
	private Target lastTarget = Target.NONE;

	MinecraftLauncher(Path gravelDir, BridgeClient bridge) {
		this.gravelDir = gravelDir.toAbsolutePath().normalize();
		this.activeProject = this.gravelDir;
		this.bridge = bridge;
		this.logFile = this.gravelDir.resolve("build").resolve("gravel-mcp").resolve("launch.log");
	}

	Path logFile() {
		return logFile;
	}

	/** The project that runs (or last ran) the game. */
	synchronized Path projectDir() {
		return activeProject;
	}

	/** The game folder (logs, saves, crash reports) of the active project. */
	Path runDir() {
		Path project = projectDir();
		return isGravel(project) ? gravelRunDir(minecraftVersion()) : project.resolve("run");
	}

	/** The Minecraft version of the last launch, else the default. Null if Gravel builds only one version. */
	synchronized String minecraftVersion() {
		return activeVersion != null ? activeVersion : defaultVersion();
	}

	/**
	 * The Minecraft versions that Gravel builds for: the tables of stonecutter.properties.toml, such as ["1.21.1"].
	 * Empty if the Gravel project builds only one version.
	 */
	List<String> versions() {
		Path toml = gravelDir.resolve("stonecutter.properties.toml");
		if (!Files.isRegularFile(toml)) {
			return List.of();
		}
		try {
			List<String> out = new ArrayList<>();
			for (String line : Files.readAllLines(toml, StandardCharsets.UTF_8)) {
				Matcher m = VERSION_TABLE.matcher(line.trim());
				if (m.matches()) {
					out.add(m.group(1));
				}
			}
			return out;
		} catch (IOException e) {
			return List.of();
		}
	}

	/** The version that the Gravel source is written for (vcsVersion in settings.gradle.kts), else the newest. */
	String defaultVersion() {
		List<String> versions = versions();
		if (versions.isEmpty()) {
			return null;
		}
		try {
			Matcher m = VCS_VERSION.matcher(Files.readString(gravelDir.resolve("settings.gradle.kts")));
			if (m.find() && versions.contains(m.group(1))) {
				return m.group(1);
			}
		} catch (IOException e) {
			// use the newest version
		}
		return versions.getLast();
	}

	/**
	 * The game folder of Gravel for a Minecraft version. The default version uses run/, the others
	 * versions/&lt;version&gt;/run/ (a world from a newer version does not open in an older one).
	 */
	Path gravelRunDir(String version) {
		if (version == null || version.equals(defaultVersion())) {
			return gravelDir.resolve("run");
		}
		return gravelDir.resolve("versions").resolve(version).resolve("run");
	}

	/**
	 * Checks a requested Minecraft version. Null gives the version of the last launch, else the default.
	 * @throws IllegalArgumentException if Gravel does not build for that version
	 */
	String resolveVersion(String requested) {
		List<String> versions = versions();
		if (isBlank(requested)) {
			return minecraftVersion();
		}
		String v = requested.trim();
		if (versions.isEmpty()) {
			throw new IllegalArgumentException("This Gravel project builds only one Minecraft version, so minecraft_version "
					+ "cannot be set.");
		}
		if (!versions.contains(v)) {
			throw new IllegalArgumentException("Gravel does not build for Minecraft " + v + ". Supported versions: "
					+ String.join(", ", versions) + ". Each one also covers the versions in its mod.mc_compat range in "
					+ "stonecutter.properties.toml.");
		}
		return v;
	}

	synchronized boolean isProcessAlive() {
		return process != null && process.isAlive();
	}

	synchronized void rememberWorld(String world) {
		lastTarget = new Target(world, null);
	}

	synchronized void rememberServer(String address) {
		lastTarget = new Target(null, address);
	}

	/**
	 * Starts the game and blocks until the mod bridge answers, the process exits, or the timeout ends.
	 * @return a message for the user
	 */
	String launch(String world, Duration timeout) throws IOException, InterruptedException {
		return launch(new Options(world, false, null, false), timeout);
	}

	/** Like {@link #launch(String, Duration)}. With music false, the game plays no music (the Gravel default). */
	String launch(String world, boolean music, Duration timeout) throws IOException, InterruptedException {
		return launch(new Options(world, music, null, false), timeout);
	}

	/**
	 * Starts the game in the given project (default: the project of the last launch, else Gravel). With rebuild, it
	 * first stops the game, builds the project, and then joins the last world or server again (unless world is given).
	 */
	String launch(Options options, Duration timeout) throws IOException, InterruptedException {
		Instant deadline = Instant.now().plus(timeout);
		Path project = options.projectDir() == null ? projectDir() : options.projectDir().toAbsolutePath().normalize();
		String version = isGravel(project) || !isBlank(options.minecraftVersion())
				? resolveVersion(options.minecraftVersion()) : versionForProject(project);
		if (!options.rebuild() && bridge.isUp()) {
			return alreadyRunning(project, version);
		}
		checkProject(project);
		Target target = isBlank(options.world()) ? Target.NONE : new Target(options.world().trim(), null);
		StringBuilder msg = new StringBuilder();
		boolean appendLog = false;

		if (options.rebuild()) {
			if (target.isNone()) {
				target = currentTarget();
			}
			if (bridge.isUp() || isProcessAlive()) {
				msg.append(stop()).append('\n');
			}
			Files.createDirectories(logFile.getParent());
			int code = runGradle(project, buildTasks(project, version), deadline);
			if (code != 0) {
				return msg + (code == TIMED_OUT ? "The build did not end before the timeout and was stopped."
						: "The build failed (code " + code + "), so the game was not started.") + "\n" + buildErrors();
			}
			msg.append("Built ").append(project).append(version != null && isGravel(project) ? " for Minecraft " + version : "")
					.append(".\n");
			appendLog = true;
		}

		if (bridge.isUp()) {
			return msg + alreadyRunning(project, version);
		}
		List<String> args = new ArrayList<>();
		if (isGravel(project)) {
			args.add(version == null ? "runClient" : ":" + version + ":runClient");
			args.add("-Pmusic=" + options.music());
			if (target.world() != null) {
				args.add("-PquickPlayWorld=" + target.world());
			} else if (target.server() != null) {
				args.add("-PquickPlayServer=" + target.server());
			}
		} else {
			args.add("runClient");
			if (!isProcessAlive()) {
				// Outside the lock: this can build the Gravel jar first.
				args.add("--init-script");
				args.add(writeInitScript(project, version, options.music(), target, deadline).toString());
			}
		}

		Process p;
		synchronized (this) {
			if (bridge.isUp()) {
				return msg + alreadyRunning(project, version);
			}
			if (isProcessAlive()) {
				p = process;
			} else {
				Files.createDirectories(logFile.getParent());
				p = startGradle(project, args, appendLog);
				process = p;
				activeProject = project;
				activeVersion = version;
				if (!target.isNone()) {
					lastTarget = target;
				}
			}
		}

		String opening = target.isNone() ? "" : " Opening " + target.describe() + ".";
		String which = version == null ? "Minecraft" : "Minecraft " + version;
		while (Instant.now().isBefore(deadline)) {
			if (bridge.isUp()) {
				return msg + which + " started from " + project + " and the Gravel bridge is ready." + opening;
			}
			if (!p.isAlive()) {
				return msg + "Minecraft process exited (code " + p.exitValue() + ") before the bridge came up.\n"
						+ "Last log lines:\n" + tailLog(40);
			}
			Thread.sleep(2000);
		}
		return msg + "Timed out after " + timeout.toSeconds() + "s waiting for the bridge. The game may still be starting"
				+ " (the first run downloads assets). Call minecraft_status to check again.\nLast log lines:\n" + tailLog(20);
	}

	/** Asks the game to quit, then kills the process tree if it does not stop. */
	String stop() throws InterruptedException {
		boolean asked = false;
		if (bridge.isUp()) {
			try {
				bridge.action("shutdown", null);
				asked = true;
			} catch (IOException e) {
				// fall through to the forced stop
			}
		}

		Process p;
		synchronized (this) {
			p = process;
		}

		Instant deadline = Instant.now().plusSeconds(30);
		while (Instant.now().isBefore(deadline)) {
			boolean processDone = p == null || !p.isAlive();
			if (processDone && !bridge.isUp()) {
				return asked ? "Minecraft stopped." : "Minecraft is not running.";
			}
			Thread.sleep(1000);
		}

		if (p != null && p.isAlive()) {
			kill(p);
			return "Minecraft did not stop in 30s, so the process was killed.";
		}
		return "The launcher process stopped, but the bridge still answers. Minecraft may have been started outside this MCP server.";
	}

	/**
	 * Stops the game if this server started it and it still runs. A game started some other way (for example from
	 * the IDE) stays open. Called when the MCP session ends.
	 */
	void stopIfLaunched() {
		synchronized (this) {
			if (buildProcess != null && buildProcess.isAlive()) {
				kill(buildProcess);
			}
			if (process == null || !process.isAlive()) {
				return;
			}
		}
		try {
			System.err.println("[gravel-mcp] session ended, stopping Minecraft: " + stop());
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	String tailLog(int lines) {
		List<String> all = readLog();
		if (all == null) {
			return Files.exists(logFile) ? "(could not read log)" : "(no launch log yet)";
		}
		return String.join("\n", all.subList(Math.max(0, all.size() - Math.max(0, lines)), all.size()));
	}

	// ---------------------------------------------------------------- helpers

	private static final int TIMED_OUT = -1;
	private static final Pattern VERSION_TABLE = Pattern.compile("\\[\"([^\"]+)\"]");
	private static final Pattern VCS_VERSION = Pattern.compile("vcsVersion\\s*=\\s*\"([^\"]+)\"");
	private static final Pattern MC_COMPAT = Pattern.compile("mod\\.mc_compat\\s*=\\s*\"([^\"]+)\"");
	private static final Pattern MINECRAFT_VERSION_PROPERTY = Pattern.compile("\\s*minecraft_version\\s*=\\s*(\\S+)\\s*");

	private synchronized String alreadyRunning(Path project, String version) {
		if (isProcessAlive() && !project.equals(activeProject)) {
			return "Minecraft is already running from " + activeProject + ". Call stop_minecraft first, or use rebuild.";
		}
		if (isProcessAlive() && version != null && activeVersion != null && !version.equals(activeVersion)) {
			return "Minecraft " + activeVersion + " is already running. Call stop_minecraft first, or use rebuild, to "
					+ "start Minecraft " + version + ".";
		}
		return "Minecraft is already running and the Gravel bridge is reachable.";
	}

	/**
	 * The Gravel build for a different mod project: the one whose Minecraft range has the minecraft_version in the
	 * project's gradle.properties. Without that property, the version of the last launch, else the default.
	 */
	String versionForProject(Path project) {
		if (versions().isEmpty()) {
			return null;
		}
		String mc = projectMinecraftVersion(project);
		if (mc == null) {
			return resolveVersion(null);
		}
		String match = buildFor(mc);
		if (match == null) {
			throw new IllegalArgumentException("The mod project uses Minecraft " + mc + " (minecraft_version in its "
					+ "gradle.properties), and no Gravel build supports it. Gravel builds for: "
					+ String.join(", ", versions()) + ". Set minecraft_version to use one of them.");
		}
		return match;
	}

	/**
	 * The Gravel build that supports a Minecraft version: the same version, else the one whose mod.mc_compat range
	 * in stonecutter.properties.toml has it (for example 1.21.7 is in the 1.21.8 range ">=1.21.6 <=1.21.8"). Null if none.
	 */
	String buildFor(String mc) {
		List<String> versions = versions();
		if (versions.contains(mc)) {
			return mc;
		}
		try {
			String table = null;
			for (String line : Files.readAllLines(gravelDir.resolve("stonecutter.properties.toml"), StandardCharsets.UTF_8)) {
				String t = line.trim();
				Matcher header = VERSION_TABLE.matcher(t);
				if (header.matches()) {
					table = header.group(1);
					continue;
				}
				Matcher compat = MC_COMPAT.matcher(t);
				if (table != null && compat.matches() && inRange(mc, compat.group(1))) {
					return table;
				}
			}
		} catch (IOException e) {
			// no match
		}
		return null;
	}

	/** True if a Minecraft version is in a fabric.mod.json range: "1.21.4", "~26.3" or "&gt;=1.21 &lt;=1.21.1". */
	static boolean inRange(String version, String range) {
		for (String part : range.trim().split("\\s+")) {
			if (part.startsWith(">=")) {
				if (compareVersions(version, part.substring(2)) < 0) return false;
			} else if (part.startsWith("<=")) {
				if (compareVersions(version, part.substring(2)) > 0) return false;
			} else if (part.startsWith(">")) {
				if (compareVersions(version, part.substring(1)) <= 0) return false;
			} else if (part.startsWith("<")) {
				if (compareVersions(version, part.substring(1)) >= 0) return false;
			} else if (part.startsWith("~")) {
				// ~26.3 is 26.3 and its patch releases (26.3.x).
				String base = part.substring(1);
				if (!version.equals(base) && !version.startsWith(base + ".")) return false;
			} else if (!version.equals(part)) {
				return false;
			}
		}
		return true;
	}

	/** Compares release versions such as 1.21.4 and 26.1.2 part by part. A missing part counts as 0. */
	static int compareVersions(String a, String b) {
		String[] x = a.split("\\.");
		String[] y = b.split("\\.");
		for (int i = 0; i < Math.max(x.length, y.length); i++) {
			int c = Integer.compare(part(x, i), part(y, i));
			if (c != 0) {
				return c;
			}
		}
		return 0;
	}

	private static int part(String[] parts, int i) {
		if (i >= parts.length) {
			return 0;
		}
		try {
			return Integer.parseInt(parts[i]);
		} catch (NumberFormatException e) {
			return 0;
		}
	}

	/** The minecraft_version in the gradle.properties of a mod project, or null. */
	static String projectMinecraftVersion(Path project) {
		Path props = project.resolve("gradle.properties");
		if (!Files.isRegularFile(props)) {
			return null;
		}
		try {
			for (String line : Files.readAllLines(props, StandardCharsets.UTF_8)) {
				Matcher m = MINECRAFT_VERSION_PROPERTY.matcher(line);
				if (m.matches()) {
					return m.group(1);
				}
			}
		} catch (IOException e) {
			// no version
		}
		return null;
	}

	boolean isGravel(Path project) {
		return project.toAbsolutePath().normalize().equals(gravelDir);
	}

	private static void checkProject(Path project) {
		if (!Files.isDirectory(project)) {
			throw new IllegalArgumentException("project_dir is not a folder: " + project);
		}
		if (!Files.exists(project.resolve(WINDOWS ? "gradlew.bat" : "gradlew"))) {
			throw new IllegalArgumentException("project_dir has no Gradle wrapper (gradlew): " + project);
		}
	}

	/** The tasks that build a project. In Gravel only the mod: the MCP server jar is in use. */
	List<String> buildTasks(Path project) {
		return buildTasks(project, null);
	}

	/** The tasks that build a project. In Gravel only the mod project for the Minecraft version. */
	List<String> buildTasks(Path project, String version) {
		if (!isGravel(project)) {
			return List.of("assemble");
		}
		return List.of(version == null ? ":assemble" : ":" + version + ":assemble");
	}

	/** The world or server the game is in now, else the last one this server saw. */
	private Target currentTarget() throws InterruptedException {
		if (bridge.isUp()) {
			try {
				JsonObject status = bridge.action("status", null);
				String world = text(status.get("world"));
				JsonElement conn = status.get("serverConnection");
				String server = conn != null && conn.isJsonObject() ? text(conn.getAsJsonObject().get("server")) : null;
				if (world != null) {
					rememberWorld(world);
				} else if (server != null) {
					rememberServer(server);
				}
			} catch (IOException e) {
				// use the remembered target
			}
		}
		synchronized (this) {
			return lastTarget;
		}
	}

	/**
	 * Writes the Gradle init script that adds Gravel (and Baritone, if Gravel has it in run/mods) to the runClient
	 * task of a different mod project, and sets the music and quick play options.
	 */
	private Path writeInitScript(Path project, String version, boolean music, Target target, Instant deadline)
			throws IOException, InterruptedException {
		List<Path> mods = new ArrayList<>();
		mods.add(gravelJar(version, deadline));
		Path gravelMods = gravelRunDir(version).resolve("mods");
		if (Files.isDirectory(gravelMods)) {
			try (Stream<Path> files = Files.list(gravelMods)) {
				files.filter(f -> {
					String n = f.getFileName().toString().toLowerCase();
					return n.startsWith("baritone") && n.endsWith(".jar");
				}).sorted().forEach(mods::add);
			}
		}
		String addMods = String.join(File.pathSeparator, mods.stream().map(Path::toString).toList());

		List<String> jvmArgs = List.of("-Dfabric.addMods=" + addMods, "-Dgravel.music=" + music);
		List<String> gameArgs = target.world() != null ? List.of("--quickPlaySingleplayer", target.world())
				: target.server() != null ? List.of("--quickPlayMultiplayer", target.server()) : List.of();

		StringBuilder s = new StringBuilder()
				.append("// Written by the Gravel MCP server for ").append(project.getFileName()).append(".\n")
				.append("// Adds Gravel to runClient. The mod project itself does not change.\n")
				.append("allprojects {\n")
				.append("\ttasks.matching { it.name == 'runClient' }.configureEach {\n")
				.append("\t\tjvmArgs(").append(groovyList(jvmArgs)).append(")\n");
		if (!gameArgs.isEmpty()) {
			s.append("\t\targs(").append(groovyList(gameArgs)).append(")\n");
		}
		s.append("\t}\n}\n");

		Path script = logFile.getParent().resolve("gravel-init.gradle");
		Files.createDirectories(script.getParent());
		Files.writeString(script, s.toString());
		return script;
	}

	static String groovyList(List<String> values) {
		return String.join(", ", values.stream()
				.map(v -> "'" + v.replace("\\", "\\\\").replace("'", "\\'") + "'")
				.toList());
	}

	/** The Gravel mod jar for a Minecraft version. Builds it first if it is not there. */
	private Path gravelJar(String version, Instant deadline) throws IOException, InterruptedException {
		Path jar = findGravelJar(version);
		if (jar == null) {
			int code = runGradle(gravelDir, List.of(version == null ? ":jar" : ":" + version + ":assemble"), deadline);
			jar = findGravelJar(version);
			if (code != 0 || jar == null) {
				throw new IOException("Could not build the Gravel jar" + (version == null ? "" : " for Minecraft " + version)
						+ " in " + gravelDir + " (code " + code + ").\n" + tailLog(30));
			}
		}
		return jar;
	}

	Path findGravelJar() throws IOException {
		return findGravelJar(null);
	}

	/** The newest Gravel mod jar for a Minecraft version (versions/&lt;version&gt;/build/libs), or null. */
	Path findGravelJar(String version) throws IOException {
		Path libs = (version == null ? gravelDir : gravelDir.resolve("versions").resolve(version))
				.resolve("build").resolve("libs");
		if (!Files.isDirectory(libs)) {
			return null;
		}
		try (Stream<Path> files = Files.list(libs)) {
			return files.filter(f -> {
				String n = f.getFileName().toString();
				return n.startsWith("gravel") && n.endsWith(".jar") && !n.endsWith("-sources.jar") && !n.endsWith("-dev.jar");
			}).max(Comparator.comparing(f -> f.toFile().lastModified())).orElse(null);
		}
	}

	private List<String> gradleCommand(Path project, List<String> args) {
		List<String> cmd = new ArrayList<>();
		if (WINDOWS) {
			cmd.add("cmd.exe");
			cmd.add("/c");
			cmd.add(project.resolve("gradlew.bat").toString());
		} else {
			cmd.add(project.resolve("gradlew").toString());
		}
		cmd.addAll(args);
		cmd.add("--console=plain");
		return cmd;
	}

	private Process startGradle(Path project, List<String> args, boolean appendLog) throws IOException {
		ProcessBuilder pb = new ProcessBuilder(gradleCommand(project, args))
				.directory(project.toFile())
				.redirectErrorStream(true)
				// Never inherit stdout: it is the MCP protocol channel.
				.redirectOutput(appendLog ? ProcessBuilder.Redirect.appendTo(logFile.toFile())
						: ProcessBuilder.Redirect.to(logFile.toFile()));
		Process p = pb.start();
		p.getOutputStream().close();
		return p;
	}

	/** Runs a Gradle build to the end. Its output goes to the launch log. @return the exit code, or TIMED_OUT */
	private int runGradle(Path project, List<String> args, Instant deadline)
			throws IOException, InterruptedException {
		Process p = startGradle(project, args, false);
		synchronized (this) {
			buildProcess = p;
		}
		long millis = Math.max(1000, Duration.between(Instant.now(), deadline).toMillis());
		if (!p.waitFor(millis, TimeUnit.MILLISECONDS)) {
			kill(p);
			return TIMED_OUT;
		}
		return p.exitValue();
	}

	/** The compiler errors and the end of the build output. */
	private String buildErrors() {
		List<String> all = readLog();
		if (all == null) {
			return tailLog(40);
		}
		List<String> errors = all.stream().filter(l -> l.contains("error:")).limit(40).toList();
		String tail = String.join("\n", all.subList(Math.max(0, all.size() - 25), all.size()));
		return errors.isEmpty() ? "Last log lines:\n" + tail
				: "Errors:\n" + String.join("\n", errors) + "\n\nLast log lines:\n" + tail;
	}

	private List<String> readLog() {
		try {
			if (!Files.exists(logFile)) {
				return null;
			}
			// Decode leniently: Gradle output on Windows is not always valid UTF-8.
			return new String(Files.readAllBytes(logFile), StandardCharsets.UTF_8).lines().toList();
		} catch (IOException e) {
			return null;
		}
	}

	private static void kill(Process p) {
		p.descendants().forEach(ProcessHandle::destroyForcibly);
		p.destroyForcibly();
	}

	private static String text(JsonElement e) {
		return e == null || e.isJsonNull() ? null : e.getAsString();
	}

	private static boolean isBlank(String s) {
		return s == null || s.isBlank();
	}
}

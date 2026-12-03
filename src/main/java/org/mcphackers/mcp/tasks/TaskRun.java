package org.mcphackers.mcp.tasks;

import static org.mcphackers.mcp.MCPPaths.*;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.json.JSONArray;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.MCPPaths;
import org.mcphackers.mcp.tasks.mode.TaskParameter;
import org.mcphackers.mcp.tools.Util;
import org.mcphackers.mcp.tools.versions.JavaRuntime;
import org.mcphackers.mcp.tools.versions.json.Rule;
import org.mcphackers.mcp.tools.versions.json.Version;
import org.mcphackers.mcp.tools.versions.json.Version.Argument;
import org.mcphackers.mcp.tools.versions.json.Version.Arguments;

public class TaskRun extends TaskStaged {

	public static final List<String> SERVER_MAIN = Arrays.asList("net.minecraft.server.Main", "net.minecraft.server.MinecraftServer", "com.mojang.minecraft.server.MinecraftServer");
	/**
	 * Mojang's launcher JSONs start applet versions through launchwrapper. It cannot start recompiled classes: its ASM 4
	 * reads class files up to Java 7, and javac writes Java 8 ones at the least. It also needs Java 8 itself.
	 */
	public static final String LAUNCHWRAPPER = "net.minecraft.launchwrapper.Launch";
	public static final String APPLET_LAUNCHER_JAR = LIB + "retromcp/applet-launcher.jar";
	/** RetroMCP's applet launcher (src/launcher), compiled for Java 8 like the game's Java, in RetroMCP's jar as a resource */
	public static final String APPLET_LAUNCHER = "org.mcphackers.mcp.start.AppletLauncher";
	private static final String APPLET_LAUNCHER_RESOURCE = "retromcp-launcher/org/mcphackers/mcp/start/AppletLauncher.class";

	/** Writes the jar with RetroMCP's applet launcher (one class) the game runs with instead of launchwrapper. */
	public static Path appletLauncher(MCP mcp) throws IOException {
		Path jar = MCPPaths.get(mcp, APPLET_LAUNCHER_JAR);
		String entry = APPLET_LAUNCHER.replace('.', '/') + ".class";
		Files.createDirectories(jar.getParent());
		try (InputStream in = TaskRun.class.getClassLoader().getResourceAsStream(APPLET_LAUNCHER_RESOURCE);
			 OutputStream os = Files.newOutputStream(jar); JarOutputStream out = new JarOutputStream(os)) {
			if (in == null) throw new IOException("RetroMCP's jar has no " + APPLET_LAUNCHER_RESOURCE);
			out.putNextEntry(new JarEntry(entry));
			out.write(Util.readAllBytes(in));
			out.closeEntry();
		}
		return jar;
	}

	public TaskRun(Side side, MCP instance) {
		super(side, instance);
	}

	public static String getMain(MCP mcp, Version version, Side side) throws IOException {
		if (side == Side.CLIENT) {
			return version.mainClass;
		}
		if (side == Side.SERVER) {
			Path jarPath = MCPPaths.get(mcp, JAR_ORIGINAL, Side.SERVER);
			try (ZipInputStream zipIn = new ZipInputStream(Files.newInputStream(jarPath))) {
				ZipEntry zipEntry;
				while ((zipEntry = zipIn.getNextEntry()) != null) {
					if (zipEntry.getName().endsWith(".class")) {
						String className = zipEntry.getName().substring(0, zipEntry.getName().length() - 6).replace('\\', '.').replace('/', '.');
						if (SERVER_MAIN.contains(className)) {
							return className;
						}
					}
				}
			}
		}
		return null;
	}

	private static List<String> getStringArguments(List<Object> objects) {
		List<String> argsList = new ArrayList<>();
		for (Object o : objects) {
			if (o instanceof String) {
				argsList.add((String) o);
			} else if (o instanceof Argument) {
				Argument arg = (Argument) o;
				if (Rule.apply(arg.rules)) {
					if (arg.value instanceof String) {
						argsList.add((String) arg.value);
					} else if (arg.value instanceof JSONArray) {
						JSONArray arr = (JSONArray) arg.value;
						for (int i = 0; i < arr.length(); i++) {
							argsList.add(arr.getString(i));
						}
					}
				}
			}
		}
		return argsList;
	}

	public static List<String> getJvmArgs(MCP mcp, Side side) {
		List<String> argsList = new ArrayList<>();
		Version ver = mcp.getCurrentVersion();
		if (ver.arguments != null) {
			argsList.addAll(getStringArguments(ver.arguments.jvm));
		} else {
			argsList.add("-Djava.library.path=${natives_directory}");
			argsList.add("-cp");
			argsList.add("${classpath}");
		}
		return argsList;
	}

	/**
	 * @param mcp
	 * @return arguments for launching client
	 */
	public static List<String> getLaunchArgs(MCP mcp, Side side) {
		Version ver = mcp.getCurrentVersion();
		Arguments args = ver.arguments;
		String mcArgs = ver.minecraftArguments;
		List<String> argsList = new ArrayList<>();
		if (args != null) {
			argsList.addAll(getStringArguments(args.game));
		} else {
			argsList.addAll(Arrays.asList(mcArgs.split(" ")));
		}

		Path gameDir = getMCDir(mcp, side);
		Path assets = gameDir.resolve("assets");

		for (int i = 0; i < argsList.size(); i++) {
			String arg = argsList.get(i);
			switch (arg) {
				case "${auth_player_name}":
					arg = "Player";
					break;
				case "${auth_session}":
				case "${auth_uuid}":
				case "${auth_access_token}":
					arg = "-";
					break;
				case "${user_properties}":
					arg = "{}";
					break;
				case "${version_name}":
					arg = ver.id;
					break;
				case "${version_type}":
					arg = ver.type;
					break;
				case "${user_type}":
					arg = "legacy";
					break;
				case "${assets_index_name}":
					arg = ver.assets;
					break;
				case "${assets_root}":
				case "${game_assets}":
					arg = assets.toString();
					break;
				case "${game_directory}":
					arg = gameDir.toString();
					break;
			}
			argsList.set(i, arg);
		}
		return argsList;
	}

	public static Path getMCDir(MCP mcp, Side side) {
		if (Side.CLIENT.equals(side)) {
			return Paths.get(".");
		}
		return MCPPaths.get(mcp, MCPPaths.PROJECT, side).relativize(MCPPaths.get(mcp, GAMEDIR, side));
	}

	/**
	 * The java program the game runs with: the folder of the gamejava option, else the runtime setup downloaded for the
	 * version (Mojang's Java 8 for old versions), else the Java that runs RetroMCP.
	 */
	public static Path gameJava(MCP mcp, Version version) throws IOException {
		String home = mcp.getOptions().getStringParameter(TaskParameter.GAME_JAVA);
		if (home != null && !home.isEmpty()) {
			Path java = JavaRuntime.executable(Paths.get(home));
			if (java == null) {
				throw new IOException("No Java in " + home + " (option " + TaskParameter.GAME_JAVA.name + ")");
			}
			return java;
		}
		if (version != null && version.javaVersion != null) {
			Path java = JavaRuntime.executable(MCPPaths.get(mcp, RUNTIME).resolve(version.javaVersion.component));
			if (java != null) {
				return java;
			}
		}
		return Paths.get(Util.getJava());
	}

	private static List<Path> getClasspath(MCP mcp, Side side, Side runSide, boolean runBuild, boolean fullBuild) throws IOException {
		List<Path> cpList = new ArrayList<>(mcp.getLibraries());
		if (runBuild) {
			// without this check a missing build would silently run the unchanged game
			Path build = MCPPaths.get(mcp, fullBuild ? BUILD_JAR : BUILD_ZIP, runSide);
			if (!Files.exists(build)) {
				throw new IOException(build + " does not exist: run build first, with the same full build option ("
						+ (fullBuild ? "on" : "off") + ")");
			}
			cpList.add(build);
			if (!fullBuild) {
				cpList.add(MCPPaths.get(mcp, JAR_ORIGINAL, runSide));
			}
		} else {
			cpList.add(MCPPaths.get(mcp, BIN, side));
			if (Files.exists(MCPPaths.get(mcp, REMAPPED, side))) {
				cpList.add(MCPPaths.get(mcp, REMAPPED, side));
			}
		}
		return cpList;
	}

	@Override
	protected Stage[] setStages() {
		return new Stage[]{
				stage(getLocalizedStage("run"), 0, () -> {
					Version currentVersion = mcp.getCurrentVersion();
					Side mcpSide = mcp.getOptions().side;
					if (mcpSide == Side.ANY) {
						mcpSide = side;
					}

					String main = getMain(mcp, currentVersion, side);
					if (main == null) {
						mcp.log("Start class not found");
						return;
					}
					// The Java of the version JSON (setup downloads it), as Mojang's launcher runs the game
					Path java = gameJava(mcp, currentVersion);
					int javaVersion = JavaRuntime.majorVersion(java);
					if (javaVersion == 0 && java.equals(Paths.get(Util.getJava()))) {
						javaVersion = JavaRuntime.parseMajor(System.getProperty("java.specification.version"));
					}
					mcp.log("Java the game runs on: " + java + (javaVersion > 0 ? " (Java " + javaVersion + ")" : ""));
					int wanted = currentVersion.javaVersion == null ? 0 : currentVersion.javaVersion.majorVersion;
					if (wanted > 0 && javaVersion > wanted) {
						String w = "The game runs on Java " + javaVersion + " but was made for Java " + wanted + ". On a scaled display its picture is smaller than its window. "
								+ "Run setup to get Mojang's Java " + wanted + ", or set " + TaskParameter.GAME_JAVA.name + " to a Java " + wanted + ".";
						mcp.log("WARNING: " + w);       // now, while the game runs; the message below shows when it ends
						addMessage(w, Task.WARNING);
					}
					boolean applet = side == Side.CLIENT && LAUNCHWRAPPER.equals(main);
					if (applet) {
						main = APPLET_LAUNCHER;
					}
					mcp.log("Using main class: " + main);

					boolean runBuild = mcp.getOptions().getBooleanParameter(TaskParameter.RUN_BUILD);
					boolean fullBuild = mcp.getOptions().getBooleanParameter(TaskParameter.FULL_BUILD);
					String[] runArgs = mcp.getOptions().getStringArrayParameter(TaskParameter.RUN_ARGS);
					List<Path> cpList = getClasspath(mcp, mcpSide, side, runBuild, fullBuild);
					if (applet) {
						cpList.add(appletLauncher(mcp));
					}

					List<String> classPath = new ArrayList<>();
					cpList.forEach(p -> classPath.add(p.toAbsolutePath().toString()));

					Path natives = MCPPaths.get(mcp, NATIVES).toAbsolutePath();

					List<String> args = new ArrayList<>();
					args.add(java.toString());
					String cpString = String.join(File.pathSeparator, classPath);
					for (String s : getJvmArgs(mcp, mcpSide)) {
						args.add(s.replace("${classpath}", cpString)
								.replace("${natives_directory}", natives.toAbsolutePath().toString())
								.replace("${launcher_name}", "RetroMCP")
								.replace("${launcher_version}", MCP.VERSION));
					}
					Collections.addAll(args, runArgs);
					args.add(main);
					if (side == Side.CLIENT) {
						List<String> gameArgs = new ArrayList<>(getLaunchArgs(mcp, mcpSide));
						Collections.addAll(gameArgs, mcp.getOptions().getStringParameter(TaskParameter.GAME_ARGS).split(" "));
						args.addAll(gameArgs);
					}
					mcp.log("Launch arguments: " + String.join(", ", args));
					// mcp.log("Classpath:\n" + String.join("\n", classPath));

					Util.runCommand(args.toArray(new String[0]), MCPPaths.get(mcp, GAMEDIR, side), true);
				})
		};
	}
}

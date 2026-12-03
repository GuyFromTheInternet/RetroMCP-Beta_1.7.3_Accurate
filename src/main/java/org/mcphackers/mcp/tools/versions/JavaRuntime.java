package org.mcphackers.mcp.tools.versions;

import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;

import org.json.JSONArray;
import org.json.JSONObject;
import org.mcphackers.mcp.tools.FileUtil;
import org.mcphackers.mcp.tools.Util;

/**
 * The Java a version runs on, as Mojang's launcher picks it: the version JSON names a runtime ("javaVersion": jre-legacy,
 * Java 8, for old versions) and the launcher downloads it from Mojang.
 * <p>
 * Old versions need it. On Java 9+ AWT scales windows with the display scaling of the system while LWJGL 2 does not, so the
 * game's picture is smaller than its window, with white bars around it.
 */
public final class JavaRuntime {
	/** Mojang's index of Java runtimes, the one its launcher reads */
	public static final String INDEX = "https://launchermeta.mojang.com/v1/products/java-runtime/2ec0cc96c44e5a76b9c8b7c39df7210883d12871/all.json";

	private JavaRuntime() {
	}

	/** This platform as Mojang's index names it, or null when the index has no such platform */
	public static String platform() {
		String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
		boolean arm = arch.contains("aarch64") || arch.startsWith("arm");
		boolean is64 = arch.contains("64");
		if (os.contains("win")) {
			return arm ? "windows-arm64" : is64 ? "windows-x64" : "windows-x86";
		}
		if (os.contains("mac")) {
			return arm ? "mac-os-arm64" : "mac-os";
		}
		if (os.contains("linux") && !arm) {
			return is64 ? "linux" : "linux-i386";
		}
		return null;
	}

	/**
	 * Downloads Mojang's runtime {@code component} for this platform into {@code dir}. Files that are there with the right
	 * SHA-1 are kept; every downloaded file is checked against the SHA-1 of Mojang's manifest.
	 *
	 * @param progress gets each file's name and the percentage done
	 * @return the runtime's version name, or null when Mojang has none for this platform
	 */
	public static String download(String component, Path dir, BiConsumer<String, Integer> progress) throws IOException {
		String platform = platform();
		if (platform == null) {
			return null;
		}
		JSONObject index = new JSONObject(new String(read(INDEX), StandardCharsets.UTF_8));
		JSONObject forPlatform = index.optJSONObject(platform);
		JSONArray entries = forPlatform == null ? null : forPlatform.optJSONArray(component);
		if (entries == null || entries.length() == 0) {
			return null;
		}
		JSONObject entry = entries.getJSONObject(0);
		JSONObject manifestMeta = entry.getJSONObject("manifest");
		byte[] manifestBytes = read(manifestMeta.getString("url"));
		if (!sha1(manifestBytes).equals(manifestMeta.getString("sha1"))) {
			throw new IOException("The manifest of Java runtime " + component + " does not match its SHA-1");
		}
		JSONObject files = new JSONObject(new String(manifestBytes, StandardCharsets.UTF_8)).getJSONObject("files");
		List<String> names = new ArrayList<>(files.keySet());
		Collections.sort(names);      // a folder before what is in it
		Path root = dir.toAbsolutePath().normalize();
		Files.createDirectories(root);
		boolean windows = platform.startsWith("windows");
		int done = 0;
		for (String name : names) {
			JSONObject f = files.getJSONObject(name);
			Path p = root.resolve(name).normalize();
			if (!p.startsWith(root)) {
				throw new IOException("Java runtime file outside its folder: " + name);
			}
			progress.accept(name, 100 * done++ / names.size());
			switch (f.getString("type")) {
				case "directory":
					Files.createDirectories(p);
					break;
				case "file": {
					JSONObject raw = f.getJSONObject("downloads").getJSONObject("raw");
					String sha1 = raw.getString("sha1");
					if (!Files.isRegularFile(p) || !sha1.equals(Util.getSHA1(p))) {
						Files.createDirectories(p.getParent());
						Path tmp = p.resolveSibling(p.getFileName() + ".download");
						FileUtil.downloadFile(raw.getString("url"), tmp);
						if (!sha1.equals(Util.getSHA1(tmp))) {
							Files.delete(tmp);
							throw new IOException("Java runtime file " + name + " does not match its SHA-1");
						}
						Files.move(tmp, p, StandardCopyOption.REPLACE_EXISTING);
					}
					if (f.optBoolean("executable") && !windows) {
						p.toFile().setExecutable(true);
					}
					break;
				}
				case "link":
					if (!windows && !Files.exists(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
						Files.createDirectories(p.getParent());
						Files.createSymbolicLink(p, Paths.get(f.getString("target")));
					}
					break;
				default:
					break;
			}
		}
		return entry.getJSONObject("version").getString("name");
	}

	/** The java program of a Java home, or of a runtime of Mojang's (on macOS in jre.bundle/Contents/Home); null if none */
	public static Path executable(Path home) {
		String exe = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win") ? "java.exe" : "java";
		for (Path h : new Path[]{home, home.resolve("jre.bundle").resolve("Contents").resolve("Home")}) {
			Path p = h.resolve("bin").resolve(exe);
			if (Files.isRegularFile(p)) {
				return p;
			}
		}
		return null;
	}

	/** The major version of the Java a java program belongs to, from the release file of its home; 0 when unknown */
	public static int majorVersion(Path java) {
		Path release = java.toAbsolutePath().getParent().getParent().resolve("release");
		if (!Files.isRegularFile(release)) {
			return 0;
		}
		try {
			for (String line : Files.readAllLines(release, StandardCharsets.ISO_8859_1)) {
				if (line.startsWith("JAVA_VERSION=")) {
					return parseMajor(line.substring("JAVA_VERSION=".length()).replace("\"", "").trim());
				}
			}
		} catch (IOException | NumberFormatException ignored) {
		}
		return 0;
	}

	/** "1.8.0_51" -> 8, "17.0.8" -> 17 */
	public static int parseMajor(String version) {
		String[] parts = version.split("[._+-]");
		int first = Integer.parseInt(parts[0]);
		return first == 1 && parts.length > 1 ? Integer.parseInt(parts[1]) : first;
	}

	private static byte[] read(String url) throws IOException {
		try (InputStream in = FileUtil.openURLStream(new URL(url))) {
			return Util.readAllBytes(in);
		}
	}

	private static String sha1(byte[] data) throws IOException {
		try {
			StringBuilder sb = new StringBuilder();
			for (byte b : MessageDigest.getInstance("SHA-1").digest(data)) {
				sb.append(String.format("%02x", b));
			}
			return sb.toString();
		} catch (NoSuchAlgorithmException e) {
			throw new IOException(e);
		}
	}
}

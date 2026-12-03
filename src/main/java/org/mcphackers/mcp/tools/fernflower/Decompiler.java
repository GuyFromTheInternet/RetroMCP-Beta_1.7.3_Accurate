package org.mcphackers.mcp.tools.fernflower;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.jetbrains.java.decompiler.main.decompiler.BaseDecompiler;
import org.jetbrains.java.decompiler.main.decompiler.DirectoryResultSaver;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.tasks.ProgressListener;
import org.mcphackers.mcp.tasks.mode.TaskParameter;

/**
 * Decompiles the remapped jar with Vineflower. Classes of the ignored packages (bundled third-party libraries) are not
 * decompiled; the decompiler reads them as a library.
 */
public class Decompiler {
	private final ProgressListener listener;
	private final Path source;
	private final List<Path> libraries;
	private final Path destination;
	private final Map<String, Object> options;
	private final String[] ignored;

	public Decompiler(ProgressListener listener, Path source, Path out, List<Path> libs, MCP mcp) {
		this.listener = listener;
		this.source = source;
		this.libraries = libs;
		this.destination = out;
		this.options = mcp.getOptions().getFernflowerOptions();
		String[] ign = mcp.getOptions().getStringArrayParameter(TaskParameter.IGNORED_PACKAGES);
		this.ignored = ign == null ? new String[0] : ign;
	}

	private boolean isIgnored(String entry) {
		for (String p : ignored) {
			String prefix = p.replace('.', '/');
			if (!prefix.isEmpty() && (entry.startsWith(prefix + "/") || entry.equals(prefix + ".class"))) return true;
		}
		return false;
	}

	public void decompile() throws IOException {
		Path dir = source.toAbsolutePath().getParent();
		Path classes = dir.resolve("decompile-classes.jar"), bundled = dir.resolve("decompile-libraries.jar");
		int count = 0;
		try (ZipFile z = new ZipFile(source.toFile());
			 ZipOutputStream a = new ZipOutputStream(Files.newOutputStream(classes));
			 ZipOutputStream b = new ZipOutputStream(Files.newOutputStream(bundled))) {
			for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
				ZipEntry e = en.nextElement();
				if (e.isDirectory() || !e.getName().endsWith(".class")) continue;
				boolean lib = isIgnored(e.getName());
				ZipOutputStream o = lib ? b : a;
				if (!lib && !e.getName().contains("$")) count++;
				o.putNextEntry(new ZipEntry(e.getName()));
				try (InputStream in = z.getInputStream(e)) {
					copy(in, o);
				}
				o.closeEntry();
			}
		}
		try {
			Files.createDirectories(destination);
			BaseDecompiler decompiler = new BaseDecompiler(new DirectoryResultSaver(destination.toFile()), options, new DecompileLogger(listener, count));
			for (Path lib : libraries) {
				if (Files.exists(lib)) decompiler.addLibrary(lib.toAbsolutePath().toFile());
			}
			decompiler.addLibrary(bundled.toFile());
			decompiler.addSource(classes.toFile());
			decompiler.decompileContext();
		} finally {
			Files.deleteIfExists(classes);
			Files.deleteIfExists(bundled);
		}
	}

	private static void copy(InputStream in, OutputStream out) throws IOException {
		byte[] buf = new byte[65536];
		int n;
		while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
	}
}

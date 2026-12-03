package org.mcphackers.mcp.tasks;

import static org.mcphackers.mcp.MCPPaths.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.MCPPaths;
import org.mcphackers.mcp.tasks.mode.TaskParameter;
import org.mcphackers.mcp.tools.FileUtil;
import org.mcphackers.mcp.tools.injector.StringLiteralRemapper;
import org.mcphackers.mcp.tools.mappings.MappingUtil;
import org.mcphackers.mcp.tools.remap.AccessFixer;
import org.mcphackers.mcp.tools.remap.JarRemapper;
import org.mcphackers.mcp.tools.remap.MappingSet;
import org.objectweb.asm.tree.ClassNode;

public class TaskReobfuscate extends TaskStaged {

	public TaskReobfuscate(Side side, MCP instance) {
		super(side, instance);
	}

	public TaskReobfuscate(Side side, MCP instance, ProgressListener listener) {
		super(side, instance, listener);
	}

	/**
	 * Package of the named namespace -> package of the obfuscated one, from the classes of the mappings. Where the classes of
	 * a package went to several packages, the one most of them went to.
	 */
	private static Map<String, String> getPackageMappings(Map<String, String> classMappings) {
		Map<String, Map<String, Integer>> counts = new HashMap<>();
		for (Entry<String, String> entry : classMappings.entrySet()) {
			int i1 = entry.getKey().lastIndexOf('/');
			int i2 = entry.getValue().lastIndexOf('/');
			String name1 = i1 == -1 ? "" : entry.getKey().substring(0, i1 + 1);
			String name2 = i2 == -1 ? "" : entry.getValue().substring(0, i2 + 1);
			counts.computeIfAbsent(name1, k -> new HashMap<>()).merge(name2, 1, Integer::sum);
		}
		Map<String, String> packageMappings = new HashMap<>();
		for (Entry<String, Map<String, Integer>> e : counts.entrySet()) {
			packageMappings.put(e.getKey(), java.util.Collections.max(e.getValue().entrySet(), Entry.comparingByValue()).getKey());
		}
		return packageMappings;
	}

	@Override
	protected Stage[] setStages() {
		return new Stage[]{
				stage(getLocalizedStage("gathermd5"), 0,
						() -> new TaskUpdateMD5(side, mcp, this).updateMD5(true)),
				stage(getLocalizedStage("reobf"), 50,
						this::reobfuscate)
		};
	}

	private void reobfuscate() throws IOException {
		final Path reobfBin = MCPPaths.get(mcp, BIN, side);
		final boolean stripSourceFile = mcp.getOptions().getBooleanParameter(TaskParameter.STRIP_SOURCE_FILE);

		if (side == Side.MERGED) {
			throw new IOException("This RetroMCP does not make merged workspaces yet");
		}
		Map<String, String> originalHashes = gatherMD5Hashes(false);
		Map<String, String> recompHashes = gatherMD5Hashes(true);

		final Path reobfDir = MCPPaths.get(mcp, REOBF_SIDE, side);
		Files.createDirectories(reobfDir);
		final Path reobfJar = MCPPaths.get(mcp, REOBF_JAR, side);
		Files.createDirectories(reobfJar.getParent());
		Files.deleteIfExists(reobfJar);

		MappingSet mappings = getMappings(side);
		JarRemapper remapper = new JarRemapper(mappings, null);
		remapper.read(reobfBin);
		remapper.mapClasses(null);
		modifyClassMappings(remapper, mappings, mcp.getOptions().getBooleanParameter(TaskParameter.OBFUSCATION));
		String[] stringRemapPackages = mcp.getOptions().getStringArrayParameter(TaskParameter.STRING_REMAP_PACKAGES);
		if (stringRemapPackages != null && stringRemapPackages.length > 0) {
			new StringLiteralRemapper(mappings, stringRemapPackages).transform(remapper.classMap());
		}
		Map<String, ClassNode> classes = remapper.remap();

		Map<String, String> reversedNames = new HashMap<>();
		Map<String, List<String>> nests = new HashMap<>();
		for (ClassNode c : remapper.classes()) {
			String obf = remapper.mappedName(c.name);
			reversedNames.put(obf, c.name);
			nests.computeIfAbsent(nest(c.name), k -> new ArrayList<>()).add(obf);
		}
		// A class goes into the build when any class of its nest (a top level class and the classes in it) changed or is new:
		// they share synthetic accessors, and javac numbers the anonymous ones by their order in the file.
		Pattern regexPattern = Pattern.compile(mcp.getOptions().getStringParameter(TaskParameter.EXCLUDED_CLASSES));
		Set<String> build = new HashSet<>();
		for (Entry<String, String> e : recompHashes.entrySet()) {
			if (!e.getValue().equals(originalHashes.get(e.getKey())) && !regexPattern.matcher(e.getKey()).matches()) {
				build.addAll(nests.getOrDefault(nest(e.getKey()), Collections.emptyList()));
			}
		}
		Path originalJar = MCPPaths.get(mcp, JAR_ORIGINAL, side);
		if (Files.exists(originalJar)) {
			AccessFixer access = new AccessFixer(classes, AccessFixer.readJar(originalJar));
			access.fix(build, obf -> nests.getOrDefault(nest(reversedNames.getOrDefault(obf, obf)), Collections.singletonList(obf)));
			for (String w : access.widened) {
				System.out.println("made public for a class of another package: " + w);
			}
			for (String p : access.problems) {
				addMessage(p, Task.WARNING);
			}
		}
		remapper.write(classes, reobfJar, c -> {
			if (stripSourceFile) c.sourceFile = null;
		});

		FileUtil.cleanDirectory(reobfDir);
		FileUtil.extract(reobfJar, reobfDir, entry -> {
			if (entry.isDirectory() || !entry.getName().endsWith(".class")) {
				return false;
			}
			String obfClassName = entry.getName().substring(0, entry.getName().length() - ".class".length());
			boolean extract = build.contains(obfClassName);
			if (extract) {
				System.out.println(reversedNames.getOrDefault(obfClassName, obfClassName) + " : " + obfClassName);
			}
			return extract;
		});
	}

	/** The top level class a class belongs to */
	private static String nest(String className) {
		int i = className.indexOf('$', className.lastIndexOf('/') + 1);
		return i < 0 ? className : className.substring(0, i);
	}

	/** Mappings from the named namespace back to the obfuscated names of this side. */
	private MappingSet getMappings(Side side) throws IOException {
		Path own = MCPPaths.get(mcp, MAPPINGS_SIDE, side);
		if (Files.exists(own)) {
			return MappingSet.read(own, "named", "official");
		}
		Path mappingsPath = MCPPaths.get(mcp, MAPPINGS);
		if (!Files.exists(mappingsPath)) {
			return new MappingSet();
		}
		final boolean srgObfuscation = mcp.getOptions().getBooleanParameter(TaskParameter.SRG_OBFUSCATION);
		List<String> nss = MappingUtil.readNamespaces(mappingsPath);
		boolean joined = srgObfuscation ? nss.contains("searge") : nss.contains("official");
		return MappingSet.read(mappingsPath, "named", joined ? (srgObfuscation ? "searge" : "official") : side.name);
	}

	/**
	 * A class the mappings do not name (a new class of a mod) goes to the obfuscated package of its named package, so it
	 * can still reach package-private members; with obfuscation on it also gets an obfuscated name.
	 */
	private void modifyClassMappings(JarRemapper remapper, MappingSet mappings, boolean obf) {
		Map<String, Integer> obfIndexes = new HashMap<>();
		Map<String, String> packageMappings = getPackageMappings(mappings.classes);
		Set<String> obfNames = new HashSet<>(mappings.classes.values());
		for (ClassNode c : remapper.classes()) {
			String className = c.name;
			if (mappings.classes.containsKey(className)) continue;
			int i1 = className.lastIndexOf('/');
			String packageName = i1 == -1 ? "" : className.substring(0, i1 + 1);
			String obfPackage = packageMappings.get(packageName);
			String clsName = i1 == -1 ? className : className.substring(i1 + 1);
			if (obf) {
				String pkg = obfPackage == null ? packageName : obfPackage;
				int obfIndex = obfIndexes.getOrDefault(pkg, 0);
				while (obfNames.contains(pkg + MappingUtil.getObfuscatedName(obfIndex))) {
					obfIndex++;
				}
				clsName = MappingUtil.getObfuscatedName(obfIndex);
				obfIndexes.put(pkg, obfIndex + 1);
				obfNames.add(pkg + clsName);
			}
			if (obf || obfPackage != null) {
				remapper.putClass(className, (obfPackage == null ? packageName : obfPackage) + clsName);
			}
		}
	}

	@Override
	public void setProgress(int progress) {
		if (step == 0) {
			int percent = (int) (progress * 0.42D);
			super.setProgress(1 + percent);
		} else {
			super.setProgress(progress);
		}
	}

	private Map<String, String> gatherMD5Hashes(boolean reobf) throws IOException {
		final Path md5 = MCPPaths.get(mcp, reobf ? MCPPaths.MD5_RO : MCPPaths.MD5, side);
		Map<String, String> hashes = new HashMap<>();

		try (Stream<String> lines = Files.lines(md5)) {
			lines.forEach((line) -> {
				String[] tokens = line.split(" ");
				hashes.put(tokens[0], tokens[1]);
			});
		}
		return hashes;
	}
}

package org.mcphackers.mcp.tasks;

import static org.mcphackers.mcp.MCPPaths.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.json.JSONObject;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.MCPPaths;
import org.mcphackers.mcp.tasks.mode.TaskParameter;
import org.mcphackers.mcp.tools.FileUtil;
import org.mcphackers.mcp.tools.fernflower.Decompiler;
import org.mcphackers.mcp.tools.mappings.MappingUtil;
import org.mcphackers.mcp.tools.remap.ClassAttributes;
import org.mcphackers.mcp.tools.remap.JarRemapper;
import org.mcphackers.mcp.tools.remap.MappingSet;
import org.mcphackers.mcp.tools.source.Source;
import org.mcphackers.mcp.tools.versions.json.AssetIndex;
import org.mcphackers.mcp.tools.versions.json.Version;
import org.objectweb.asm.tree.ClassNode;

public class TaskDecompile extends TaskStaged {
	/*
	 * Indexes of stages for plugin overrides
	 */
	public static final int STAGE_PREPARE = 0;
	public static final int STAGE_REMAP = 1;
	public static final int STAGE_DECOMPILE = 2;
	public static final int STAGE_IDE_PROJECTS = 3;
	public static final int STAGE_PATCH = 4;
	public static final int STAGE_COPY_SOURCE = 5;
	public static final int STAGE_MD5 = 6;

	public TaskDecompile(Side side, MCP instance) {
		super(side, instance);
	}

	public TaskDecompile(Side side, MCP instance, ProgressListener listener) {
		super(side, instance, listener);
	}

	/**
	 * Mappings from the obfuscated names of a side to the named namespace: conf/&lt;side&gt;.tiny (official -> named), or else
	 * conf/mappings.tiny as RetroMCP has always read it (official -> named, or &lt;side&gt; -> named).
	 *
	 * @return null when there are no mappings
	 */
	public static MappingSet getMappings(MCP mcp, Side side) throws IOException {
		Path own = MCPPaths.get(mcp, MAPPINGS_SIDE, side);
		if (Files.exists(own)) {
			return MappingSet.read(own, "official", "named");
		}
		Path joined = MCPPaths.get(mcp, MAPPINGS);
		if (!Files.exists(joined)) {
			return null;
		}
		boolean official = MappingUtil.readNamespaces(joined).contains("official");
		return MappingSet.read(joined, official ? "official" : side.name, "named");
	}

	public static ClassAttributes getAttributes(MCP mcp, Side side) throws IOException {
		Path p = MCPPaths.get(mcp, ATTRIBUTES, side);
		return Files.exists(p) ? ClassAttributes.read(p) : null;
	}

	@Override
	protected Stage[] setStages() {
		final Path remapped = MCPPaths.get(mcp, REMAPPED, side);
		final Path ffOut = MCPPaths.get(mcp, SOURCE_UNPATCHED, side);
		final Path srcPath = MCPPaths.get(mcp, SOURCE, side);
		final Path patchesPath = MCPPaths.get(mcp, CONF_PATCHES, side);

		return new Stage[]{stage(getLocalizedStage("prepare"), 0, () -> {
			if (side == Side.MERGED) {
				throw new IOException("This RetroMCP does not make merged workspaces yet: decompile the client and the server on their own");
			}
			FileUtil.cleanDirectory(MCPPaths.get(mcp, PROJECT, side));
			FileUtil.createDirectories(MCPPaths.get(mcp, JARS_DIR, side));
			FileUtil.createDirectories(MCPPaths.get(mcp, MD5_DIR, side));
			Files.createDirectories(MCPPaths.get(mcp, GAMEDIR, side));
		}), stage(getLocalizedStage("remap"), 2, this::remap),
		stage(getLocalizedStage("decompile"), 3, () -> {
			new Decompiler(this, remapped, ffOut, mcp.getLibraries(), mcp).decompile();
		}), stage(getLocalizedStage("create_ide_projects"), () -> new TaskGenerateProject(side, mcp).doTask()),
		stage(getLocalizedStage("patch"), 88, () -> {
			if (mcp.getOptions().getBooleanParameter(TaskParameter.PATCHES) && Files.exists(patchesPath)) {
				TaskApplyPatch.patch(this, ffOut, ffOut, patchesPath);
			}
			if (!MCP.SOURCE_ADAPTERS.isEmpty()) {
				Source.modify(ffOut, MCP.SOURCE_ADAPTERS);
			}
		}), stage(getLocalizedStage("copysrc"), 90, () -> {
			if (mcp.getOptions().getBooleanParameter(TaskParameter.DECOMPILE_RESOURCES)) {
				copyResources(remapped, ffOut);
			}
			Files.createDirectories(srcPath);
			FileUtil.compress(ffOut, MCPPaths.get(mcp, SOURCE_JAR, side));
			if (mcp.getOptions().getBooleanParameter(TaskParameter.OUTPUT_SRC)) {
				FileUtil.deletePackages(ffOut, mcp.getOptions().getStringArrayParameter(TaskParameter.IGNORED_PACKAGES));
				FileUtil.copyDirectory(ffOut, srcPath);
			}

			// Copy asset indexes if client/merged
			if (side.includesClient()) {
				Path assets = MCPPaths.get(mcp, JARS).resolve("assets");
				if (Files.exists(assets)) {
					FileUtil.copyDirectory(assets, MCPPaths.get(mcp, GAMEDIR, side).resolve("assets"));
				}
				copyLegacyResources();
			}
		}), stage(getLocalizedStage("recompile"), 95, () -> new TaskUpdateMD5(side, mcp, this).doTask()),};
	}

	/**
	 * The original jar with the names of the mappings, and with what the attributes file puts back: generic signatures,
	 * inner classes, throws lists, and variable tables that name every parameter and local variable.
	 */
	public void remap() throws IOException {
		final Path out = MCPPaths.get(mcp, REMAPPED, side);
		final boolean stripGenerics = mcp.getOptions().getBooleanParameter(TaskParameter.STRIP_GENERICS);
		MappingSet mappings = getMappings(mcp, side);
		ClassAttributes attributes = stripGenerics ? null : getAttributes(mcp, side);
		JarRemapper remapper = new JarRemapper(mappings == null ? new MappingSet() : mappings, attributes);
		remapper.read(MCPPaths.get(mcp, JAR_ORIGINAL, side));
		remapper.mapClasses("net/minecraft/src/");
		Map<String, ClassNode> classes = remapper.remap();
		remapper.write(classes, out, c -> {
			if (stripGenerics) {
				c.signature = null;
				c.fields.forEach(f -> f.signature = null);
				c.methods.forEach(m -> {
					m.signature = null;
					m.localVariables = null;
				});
			}
		});
		if (remapper.untypedVariables > 0) {
			addMessage(remapper.untypedVariables + " local variables of the mappings have no type in the attributes file and were left out", Task.WARNING);
		}
	}

	/**
	 * Versions before 1.6 read sounds and music from resources/ in the game folder by their names; the assets are stored
	 * by hash. Puts them there under their names.
	 */
	private void copyLegacyResources() throws IOException {
		Version version = mcp.getCurrentVersion();
		if (version == null || version.assets == null) return;
		Path jars = MCPPaths.get(mcp, JARS);
		Path index = jars.resolve("assets/indexes/" + version.assets + ".json");
		if (!Files.exists(index)) return;
		AssetIndex assets = AssetIndex.from(new JSONObject(new String(Files.readAllBytes(index), StandardCharsets.UTF_8)));
		if (!assets.map_to_resources && !assets.virtual) return;
		Path from = jars.resolve(assets.map_to_resources ? "resources" : "assets/objects");
		Path to = MCPPaths.get(mcp, GAMEDIR, side).resolve("resources");
		for (Map.Entry<String, AssetIndex.Asset> e : assets.objects.entrySet()) {
			Path src = from.resolve(e.getValue().downloadPath());
			Path dst = to.resolve(e.getKey());
			if (Files.exists(src) && !Files.exists(dst)) {
				Files.createDirectories(dst.getParent());
				Files.copy(src, dst);
			}
		}
	}

	private static void copyResources(Path jar, Path dir) throws IOException {
		try (ZipFile z = new ZipFile(jar.toFile())) {
			for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
				ZipEntry e = en.nextElement();
				if (e.isDirectory() || e.getName().endsWith(".class") || e.getName().startsWith("META-INF/")) continue;
				Path p = dir.resolve(e.getName());
				Files.createDirectories(p.getParent());
				Files.copy(z.getInputStream(e), p, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
			}
		}
	}

	@Override
	public void setProgress(int progress) {
		switch (step) {
			case STAGE_DECOMPILE: {
				int percent = (int) (progress * 0.82D);
				super.setProgress(3 + percent);
				break;
			}
			case STAGE_MD5: {
				int percent = (int) (progress * 0.04D);
				super.setProgress(96 + percent);
				break;
			}
			default:
				super.setProgress(progress);
				break;
		}
	}
}

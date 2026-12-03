package org.mcphackers.mcp.tasks;

import static org.mcphackers.mcp.MCPPaths.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import codechicken.diffpatch.DiffOperation;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.MCPPaths;
import org.mcphackers.mcp.tools.Util;

public class TaskCreatePatch extends TaskStaged {
	public TaskCreatePatch(Side side, MCP instance) {
		super(side, instance);
	}

	@Override
	protected Stage[] setStages() {
		return new Stage[]{
				stage(getLocalizedStage("createpatch"), 0, () -> {
					Path srcPathUnpatched = MCPPaths.get(mcp, SOURCE_UNPATCHED, side);
					Path srcPathPatched = MCPPaths.get(mcp, SOURCE, side);
					Path patchesOut = MCPPaths.get(mcp, PATCHES, side);
					setProgress(getLocalizedStage("createpatch"));
					if (!Files.exists(srcPathPatched)) {
						IOException t = new IOException("Patched " + side.name + " sources cannot be found!");
						Util.throwExceptionInIDE(t);
						throw t;
					}
					if (!Files.exists(srcPathUnpatched)) {
						IOException t = new IOException("Unpatched " + side.name + " sources cannot be found!");
						Util.throwExceptionInIDE(t);
						throw t;
					}
					createDiffOperation(srcPathUnpatched, srcPathPatched, patchesOut);
				})
		};
	}

	public boolean createDiffOperation(Path aPath, Path bPath, Path outputPath) throws Exception {
		DiffOperation diffOperation = DiffOperation.builder()
				.lineSeparator(mcp.getOptions().getSourceLineSeparator())
				.aPath(aPath)
				.bPath(bPath)
				.aPrefix(null)
				.bPrefix(null)
				.singleDiff(true)
				.outputPath(outputPath)
				.filter(p -> p.endsWith(".java"))
				.build();
		boolean changed = diffOperation.doDiff();
		// The library writes a diff of folders with the system's line separator whatever lineSeparator says
		String separator = mcp.getOptions().getSourceLineSeparator();
		if (Files.isRegularFile(outputPath)) {
			String text = new String(Files.readAllBytes(outputPath), StandardCharsets.UTF_8).replace("\r\n", "\n");
			Files.write(outputPath, (separator.equals("\n") ? text : text.replace("\n", separator)).getBytes(StandardCharsets.UTF_8));
		}
		return changed;
	}
}

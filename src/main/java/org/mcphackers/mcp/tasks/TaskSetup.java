package org.mcphackers.mcp.tasks;

import static org.mcphackers.mcp.MCPPaths.*;

import java.io.BufferedWriter;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.json.JSONObject;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.MCPPaths;
import org.mcphackers.mcp.tasks.mode.TaskMode;
import org.mcphackers.mcp.tasks.mode.TaskParameter;
import org.mcphackers.mcp.tools.FileUtil;
import org.mcphackers.mcp.tools.Util;
import org.mcphackers.mcp.tools.versions.DownloadData;
import org.mcphackers.mcp.tools.versions.JavaRuntime;
import org.mcphackers.mcp.tools.versions.VersionParser;
import org.mcphackers.mcp.tools.versions.VersionParser.VersionData;
import org.mcphackers.mcp.tools.versions.json.Version;

public class TaskSetup extends TaskStaged {

	private long libsSize = 0;

	public TaskSetup(MCP instance) {
		super(Side.ANY, instance);
	}

	@Override
	protected Stage[] setStages() {
		return new Stage[]{
				stage(getLocalizedStage("setup"), 0, () -> {
					new TaskCleanup(mcp).cleanup();
					FileUtil.createDirectories(MCPPaths.get(mcp, JARS));
					FileUtil.createDirectories(MCPPaths.get(mcp, LIB));
					FileUtil.createDirectories(MCPPaths.get(mcp, NATIVES));

					setProgress(getLocalizedStage("setup"), 1);
					VersionParser versionParser = mcp.getVersionParser();
					String chosenVersion = mcp.getOptions().getStringParameter(TaskParameter.SETUP_VERSION);
					VersionData chosenVersionData;

					// Keep asking until chosenVersion equals one of the versionData
					while (true) {
						chosenVersionData = versionParser.getVersion(chosenVersion);
						if (chosenVersionData != null) {
							break;
						}
						chosenVersion = mcp.inputString(TaskMode.SETUP.getFullName(), MCP.TRANSLATOR.translateKey("task.setup.selectVersion"));
					}

					JSONObject versionJsonObj;
					try (InputStream versionStream = FileUtil.openLocation(chosenVersionData.url, mcp.getWorkingDir())) {
						versionJsonObj = new JSONObject(new String(Util.readAllBytes(versionStream), StandardCharsets.UTF_8));
					}
					Version versionJson = Version.from(versionJsonObj);
					FileUtil.createDirectories(MCPPaths.get(mcp, CONF));

					if (chosenVersionData.resources != null) {
						setProgress(getLocalizedStage("download", chosenVersionData.resources), 2);
						try (InputStream resources = FileUtil.openLocation(chosenVersionData.resources, mcp.getWorkingDir())) {
							FileUtil.extract(resources, MCPPaths.get(mcp, CONF));
						}
					}

					DownloadData dlData = new DownloadData(mcp, versionJson);
					dlData.performDownload((dl, totalSize) -> {
						libsSize += dl.downloadSize();
						int percent = (int) ((double) libsSize / totalSize * 97D);
						setProgress(getLocalizedStage("download", dl.downloadURL()), 3 + percent);
					});
					Path natives = MCPPaths.get(mcp, NATIVES);
					for (Path nativeArchive : DownloadData.getNatives(MCPPaths.get(mcp, LIB), versionJson)) {
						FileUtil.extract(nativeArchive, natives);
					}
					// The Java the game runs on, from Mojang, as its launcher does (jre-legacy: Java 8)
					if (versionJson.javaVersion != null) {
						String component = versionJson.javaVersion.component;
						String runtime = JavaRuntime.download(component, MCPPaths.get(mcp, RUNTIME).resolve(component),
								(file, percent) -> setProgress(getLocalizedStage("download", component + "/" + file), Math.min(99, 3 + percent * 97 / 100)));
						if (runtime == null) {
							addMessage("Mojang has no Java runtime '" + component + "' for this system. The game will run on the Java that runs RetroMCP; set "
									+ TaskParameter.GAME_JAVA.name + " to a Java " + versionJson.javaVersion.majorVersion + " to run it as it was made to run.", Task.WARNING);
						} else {
							mcp.log("Java the game runs on: " + component + " " + runtime);
						}
					}
					try (BufferedWriter writer = Files.newBufferedWriter(MCPPaths.get(mcp, VERSION))) {
						versionJsonObj.write(writer, 1, 0);
					}
					mcp.setCurrentVersion(versionJson);
				})
		};
	}
}

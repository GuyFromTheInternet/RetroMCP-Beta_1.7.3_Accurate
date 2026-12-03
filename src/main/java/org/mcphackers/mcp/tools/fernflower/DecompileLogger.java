package org.mcphackers.mcp.tools.fernflower;

import org.jetbrains.java.decompiler.main.extern.IFernflowerLogger;
import org.mcphackers.mcp.MCP;
import org.mcphackers.mcp.tasks.ProgressListener;

public class DecompileLogger extends IFernflowerLogger {

	private final ProgressListener listener;
	private final int total;
	private int written;

	/**
	 * @param total number of classes to decompile, for the progress bar
	 */
	public DecompileLogger(ProgressListener listener, int total) {
		this.listener = listener;
		this.total = Math.max(1, total);
		setSeverity(Severity.WARN);
	}

	@Override
	public void writeMessage(String message, Severity severity) {
		if (severity == Severity.ERROR) {
			System.err.println(message);
		}
	}

	@Override
	public void writeMessage(String message, Severity severity, Throwable t) {
		if (severity == Severity.ERROR) {
			System.err.println(message);
			if (t != null) t.printStackTrace();
		}
	}

	@Override
	public void startReadingClass(String className) {
		listener.setProgress(MCP.TRANSLATOR.translateKey("task.stage.decompile") + " " + className);
	}

	@Override
	public synchronized void endWriteClass() {
		written++;
		listener.setProgress(Math.min(100, (int) ((double) written / total * 100)));
	}
}

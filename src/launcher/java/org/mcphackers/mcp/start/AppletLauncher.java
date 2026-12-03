package org.mcphackers.mcp.start;

import java.applet.Applet;
import java.applet.AppletStub;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.event.WindowEvent;
import java.awt.event.WindowListener;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.HashMap;
import java.util.Map;

/**
 * Starts a Minecraft version that is an applet (classic to beta), the way the launcher did: a window, an applet stub that
 * answers the username and session parameters, and the game folder set in the static File field the game keeps it in.
 *
 * <p>Mojang's launchwrapper does the same, but its ASM 4 cannot read the class files javac writes (Java 8 and newer).
 * RetroMCP puts this class alone in a jar on the game's class path. It runs in the game's JVM, so it is compiled for Java 8
 * (task compileAppletLauncher), the Java Mojang runs these versions on. Arguments, as in the launcher JSON of these versions:
 * {@code <username> <session> --gameDir <dir> [--assetsDir <dir>]}
 */
public class AppletLauncher extends Applet implements AppletStub, WindowListener {
	private final Map<String, String> params = new HashMap<>();
	private Applet applet;

	public static void main(String[] args) throws Exception {
		AppletLauncher launcher = new AppletLauncher();
		File gameDir = new File(".");
		int positional = 0;
		for (int i = 0; i < args.length; i++) {
			if (args[i].startsWith("--")) {
				if (args[i].equals("--gameDir") && i + 1 < args.length) gameDir = new File(args[i + 1]);
				i++;
			} else if (positional++ == 0) {
				launcher.params.put("username", args[i]);
			} else {
				launcher.params.put("sessionid", args[i]);
			}
		}
		launcher.params.putIfAbsent("username", "Player");
		launcher.params.putIfAbsent("sessionid", "-");
		launcher.start(gameDir.getCanonicalFile());
	}

	private void start(File gameDir) throws Exception {
		Class<?> appletClass = Class.forName("net.minecraft.client.MinecraftApplet");
		applet = (Applet) appletClass.getConstructor().newInstance();
		setGameDir(appletClass, gameDir);

		Frame frame = new Frame("Minecraft");
		frame.setBackground(Color.BLACK);
		frame.setLayout(new BorderLayout());
		setLayout(new BorderLayout());
		setPreferredSize(new Dimension(854, 480));
		add(applet, BorderLayout.CENTER);
		frame.add(this, BorderLayout.CENTER);
		frame.pack();
		frame.setLocationRelativeTo(null);
		frame.addWindowListener(this);
		applet.setStub(this);
		frame.setVisible(true);
		validate();
		applet.init();
		applet.start();
	}

	/** The game keeps its folder in a static File field of the class the applet holds (Minecraft). */
	private static void setGameDir(Class<?> appletClass, File gameDir) throws Exception {
		for (Field f : appletClass.getDeclaredFields()) {
			Class<?> t = f.getType();
			if (t.isPrimitive() || t.getName().startsWith("java")) continue;
			for (Field g : t.getDeclaredFields()) {
				if (Modifier.isStatic(g.getModifiers()) && g.getType() == File.class) {
					g.setAccessible(true);
					g.set(null, gameDir);
					System.out.println("Game folder: " + gameDir + " (" + t.getName() + "." + g.getName() + ")");
					return;
				}
			}
		}
		System.out.println("No game folder field found; the game picks its own folder");
	}

	@Override
	public void appletResize(int width, int height) {
	}

	@Override
	public boolean isActive() {
		return true;
	}

	@Override
	public URL getDocumentBase() {
		try {
			return new URL("http://www.minecraft.net/game/");
		} catch (MalformedURLException e) {
			return null;
		}
	}

	@Override
	public URL getCodeBase() {
		try {
			return new URL("http://www.minecraft.net/game/");
		} catch (MalformedURLException e) {
			return null;
		}
	}

	@Override
	public String getParameter(String name) {
		return params.get(name);
	}

	@Override
	public void windowClosing(WindowEvent e) {
		new Thread(() -> {
			try {
				Thread.sleep(30000);
			} catch (InterruptedException ignored) {
			}
			System.out.println("The game did not stop in 30 seconds");
			System.exit(1);
		}, "Exit timeout").start();
		if (applet != null) {
			applet.stop();
			applet.destroy();
		}
		System.exit(0);
	}

	@Override
	public void windowOpened(WindowEvent e) {
	}

	@Override
	public void windowClosed(WindowEvent e) {
	}

	@Override
	public void windowIconified(WindowEvent e) {
	}

	@Override
	public void windowDeiconified(WindowEvent e) {
	}

	@Override
	public void windowActivated(WindowEvent e) {
	}

	@Override
	public void windowDeactivated(WindowEvent e) {
	}
}

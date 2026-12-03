package org.mcphackers.mcp.tools.remap;

import static org.objectweb.asm.Opcodes.*;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.MultiANewArrayInsnNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;

/**
 * Gives reobfuscated classes the access the JVM needs once they are back in the obfuscated packages.
 * <p>
 * The obfuscator moved most classes into the default package and made public what a class of another package uses. The
 * decompiled source has that access for everything it declares, but javac makes its own anonymous classes, their
 * constructors and its synthetic accessors package-private: an anonymous class of {@code net.minecraft.server.MinecraftServer}
 * goes back to the default package, and the server fails with an {@link IllegalAccessError}. So:
 * <ol>
 * <li>a class or member the original jar has gets at least the original's access;</li>
 * <li>a class or member that a class going into the build uses from another package becomes public. When it is in a class
 * that would not go into the build (the original's would run, with the old access), that class and the classes of its
 * source file go into the build too.</li>
 * </ol>
 * A class or member of the original jar or a library that is out of reach cannot be fixed: {@link #problems} lists it.
 */
public final class AccessFixer {
	private static final int VISIBILITY = ACC_PUBLIC | ACC_PROTECTED | ACC_PRIVATE;

	/** Reobfuscated classes by obfuscated name */
	private final Map<String, ClassNode> classes;
	/** Classes of the original jar (without code) by name */
	private final Map<String, ClassNode> original;
	public final List<String> problems = new ArrayList<>();
	/** Classes and members made public beyond the original's access, as "owner" or "owner.name desc" */
	public final List<String> widened = new ArrayList<>();

	public AccessFixer(Map<String, ClassNode> classes, Map<String, ClassNode> original) {
		this.classes = classes;
		this.original = original;
	}

	public static Map<String, ClassNode> readJar(Path jar) throws IOException {
		Map<String, ClassNode> out = new HashMap<>();
		try (ZipFile z = new ZipFile(jar.toFile())) {
			for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
				ZipEntry e = en.nextElement();
				if (!e.getName().endsWith(".class")) continue;
				ClassNode n = new ClassNode();
				try (InputStream in = z.getInputStream(e)) {
					new ClassReader(in).accept(n, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
				}
				out.put(n.name, n);
			}
		}
		return out;
	}

	/**
	 * @param build the classes going into the build (obfuscated names); classes added for access are added to it
	 * @param nest the classes of the same source file as a class, itself included
	 */
	public void fix(Set<String> build, Function<String, Iterable<String>> nest) {
		for (ClassNode c : classes.values()) {
			keepOriginal(c);
		}
		Set<String> publicClasses = new HashSet<>();
		Deque<String> work = new ArrayDeque<>(build);
		Set<String> seen = new HashSet<>();
		while (!work.isEmpty()) {
			ClassNode from = classes.get(work.pop());
			if (from == null || !seen.add(from.name)) continue;
			for (String target : uses(from, publicClasses)) {
				if (!build.contains(target)) {
					for (String n : nest.apply(target)) {
						if (build.add(n)) work.add(n);
					}
				}
			}
		}
		for (ClassNode c : classes.values()) {
			for (InnerClassNode ic : c.innerClasses) {
				if (publicClasses.contains(ic.name)) ic.access = (ic.access & ~VISIBILITY) | ACC_PUBLIC;
			}
		}
	}

	/** The original's access where it was wider */
	private void keepOriginal(ClassNode c) {
		ClassNode o = original.get(c.name);
		if (o == null) return;
		c.access = widen(c.access, o.access);
		for (FieldNode f : c.fields) {
			for (FieldNode of : o.fields) {
				if (of.name.equals(f.name) && of.desc.equals(f.desc)) f.access = widen(f.access, of.access);
			}
		}
		for (MethodNode m : c.methods) {
			for (MethodNode om : o.methods) {
				if (om.name.equals(m.name) && om.desc.equals(m.desc)) m.access = widen(m.access, om.access);
			}
		}
		for (InnerClassNode ic : c.innerClasses) {
			for (InnerClassNode oic : o.innerClasses) {
				if (oic.name.equals(ic.name)) ic.access = widen(ic.access, oic.access);
			}
		}
	}

	/** Makes public what {@code from} uses from other packages; returns the classes changed for it */
	private Set<String> uses(ClassNode from, Set<String> publicClasses) {
		Set<String> changed = new HashSet<>();
		List<String> types = new ArrayList<>();
		if (from.superName != null) types.add(from.superName);
		types.addAll(from.interfaces);
		for (MethodNode m : from.methods) {
			for (TryCatchBlockNode t : m.tryCatchBlocks) {
				if (t.type != null) types.add(t.type);
			}
			for (AbstractInsnNode insn : m.instructions) {
				if (insn instanceof TypeInsnNode) {
					types.add(element(((TypeInsnNode) insn).desc));
				} else if (insn instanceof MultiANewArrayInsnNode) {
					types.add(element(((MultiANewArrayInsnNode) insn).desc));
				} else if (insn instanceof LdcInsnNode && ((LdcInsnNode) insn).cst instanceof Type) {
					Type t = (Type) ((LdcInsnNode) insn).cst;
					if (t.getSort() == Type.OBJECT || t.getSort() == Type.ARRAY) types.add(element(t.getInternalName()));
				} else if (insn instanceof FieldInsnNode) {
					FieldInsnNode f = (FieldInsnNode) insn;
					types.add(element(f.owner));
					member(from, f.owner, f.name, f.desc, true, changed);
				} else if (insn instanceof MethodInsnNode) {
					MethodInsnNode mi = (MethodInsnNode) insn;
					if (mi.owner.startsWith("[")) continue;
					types.add(mi.owner);
					member(from, mi.owner, mi.name, mi.desc, false, changed);
				} else if (insn instanceof InvokeDynamicInsnNode) {
					for (Object arg : ((InvokeDynamicInsnNode) insn).bsmArgs) {
						if (arg instanceof Handle) {
							Handle h = (Handle) arg;
							types.add(h.getOwner());
							member(from, h.getOwner(), h.getName(), h.getDesc(), h.getTag() <= H_PUTSTATIC, changed);
						}
					}
				}
			}
		}
		for (String type : types) {
			if (type == null || samePackage(type, from.name)) continue;
			ClassNode c = classes.get(type);
			if (c != null) {
				if ((c.access & ACC_PUBLIC) == 0) {
					c.access |= ACC_PUBLIC;
					publicClasses.add(c.name);
					changed.add(c.name);
					widened.add(c.name);
				}
			} else if (original.containsKey(type) && (original.get(type).access & ACC_PUBLIC) == 0) {
				problems.add(from.name + " uses " + type + ", which is not public in the original jar");
			}
		}
		return changed;
	}

	private void member(ClassNode from, String owner, String name, String desc, boolean field, Set<String> changed) {
		ClassNode declaring = declaring(owner, name, desc, field, new HashSet<>());
		if (declaring == null) return;      // outside the jar
		int access = access(declaring, name, desc, field);
		if ((access & ACC_PUBLIC) != 0 || declaring.name.equals(from.name)) return;
		if ((access & ACC_PRIVATE) == 0 && samePackage(declaring.name, from.name)) return;
		if ((access & ACC_PROTECTED) != 0 && isSubclass(from.name, declaring.name, new HashSet<>())) return;
		if (classes.get(declaring.name) != declaring) {
			problems.add(from.name + " uses " + declaring.name + "." + name + " " + desc + ", which it cannot reach in the original jar");
			return;
		}
		if (field) {
			for (FieldNode f : declaring.fields) {
				if (f.name.equals(name) && f.desc.equals(desc)) f.access = (f.access & ~VISIBILITY) | ACC_PUBLIC;
			}
		} else {
			for (MethodNode m : declaring.methods) {
				if (m.name.equals(name) && m.desc.equals(desc)) m.access = (m.access & ~VISIBILITY) | ACC_PUBLIC;
			}
		}
		changed.add(declaring.name);
		widened.add(declaring.name + "." + name + " " + desc);
	}

	/** The class that declares a member, as the JVM resolves it (close enough for access: class, superclasses, interfaces) */
	private ClassNode declaring(String owner, String name, String desc, boolean field, Set<String> seen) {
		ClassNode c = node(owner);
		if (c == null || !seen.add(owner)) return null;
		if (access(c, name, desc, field) != -1) return c;
		if (c.superName != null) {
			ClassNode d = declaring(c.superName, name, desc, field, seen);
			if (d != null) return d;
		}
		for (String i : c.interfaces) {
			ClassNode d = declaring(i, name, desc, field, seen);
			if (d != null) return d;
		}
		return null;
	}

	private boolean isSubclass(String cls, String of, Set<String> seen) {
		if (cls.equals(of)) return true;
		ClassNode c = node(cls);
		return c != null && seen.add(cls) && c.superName != null && isSubclass(c.superName, of, seen);
	}

	private ClassNode node(String name) {
		ClassNode c = classes.get(name);
		return c != null ? c : original.get(name);
	}

	private static int access(ClassNode c, String name, String desc, boolean field) {
		if (field) {
			for (FieldNode f : c.fields) if (f.name.equals(name) && f.desc.equals(desc)) return f.access;
		} else {
			for (MethodNode m : c.methods) if (m.name.equals(name) && m.desc.equals(desc)) return m.access;
		}
		return -1;
	}

	/** public > protected > package > private */
	private static int rank(int access) {
		return (access & ACC_PUBLIC) != 0 ? 3 : (access & ACC_PROTECTED) != 0 ? 2 : (access & ACC_PRIVATE) != 0 ? 0 : 1;
	}

	private static int widen(int access, int floor) {
		int want = rank(floor);
		if (want <= rank(access)) return access;
		return (access & ~VISIBILITY) | (want == 3 ? ACC_PUBLIC : want == 2 ? ACC_PROTECTED : 0);
	}

	private static String element(String type) {
		if (!type.startsWith("[")) return type;
		Type t = Type.getType(type).getElementType();
		return t.getSort() == Type.OBJECT ? t.getInternalName() : null;
	}

	private static boolean samePackage(String a, String b) {
		int i = a.lastIndexOf('/'), j = b.lastIndexOf('/');
		return i == j && a.regionMatches(0, b, 0, Math.max(i, 0));
	}
}

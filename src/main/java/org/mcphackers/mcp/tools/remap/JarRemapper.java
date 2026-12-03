package org.mcphackers.mcp.tools.remap;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.MethodRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InnerClassNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.ParameterNode;

/**
 * Renames the classes of a jar or a class folder with a {@link MappingSet}, and puts back what obfuscation took away
 * ({@link ClassAttributes}): generic signatures, inner classes, throws lists, and variable tables with the names of
 * parameters and local variables, so the decompiler prints them.
 *
 * <p>A member reference is renamed by the mapping of the class that declares the member: a call made through a subclass, or
 * a field read through one, finds the declaring class up the hierarchy (super classes first, then interfaces).
 */
public final class JarRemapper {
	private final MappingSet mappings;
	private final ClassAttributes attributes;
	private final Map<String, ClassNode> classes = new LinkedHashMap<>();
	private final Map<String, byte[]> resources = new LinkedHashMap<>();
	private final Map<String, String> classMap = new HashMap<>();
	/** variables of the tiny file that the attributes have no row for: they cannot be typed and are left out */
	public int untypedVariables;

	public JarRemapper(MappingSet mappings, ClassAttributes attributes) {
		this.mappings = mappings;
		this.attributes = attributes;
	}

	/** Reads the classes and the other files of a jar or a folder. */
	public JarRemapper read(Path input) throws IOException {
		if (Files.isDirectory(input)) {
			List<Path> files;
			try (Stream<Path> s = Files.walk(input)) {
				files = s.filter(Files::isRegularFile).collect(Collectors.toList());
			}
			for (Path p : files) add(input.relativize(p).toString().replace('\\', '/'), Files.readAllBytes(p));
		} else {
			try (ZipFile z = new ZipFile(input.toFile())) {
				for (Enumeration<? extends ZipEntry> en = z.entries(); en.hasMoreElements(); ) {
					ZipEntry e = en.nextElement();
					if (e.isDirectory()) continue;
					byte[] b;
					try (java.io.InputStream in = z.getInputStream(e)) {
						b = readAll(in);
					}
					add(e.getName(), b);
				}
			}
		}
		return this;
	}

	private void add(String name, byte[] data) {
		if (name.endsWith(".class")) {
			ClassNode n = new ClassNode();
			new ClassReader(data).accept(n, 0);
			classes.put(n.name, n);
		} else if (!isSignatureFile(name)) {
			resources.put(name, data);
		}
	}

	private static boolean isSignatureFile(String name) {
		String n = name.toUpperCase();
		return n.equals("META-INF/MANIFEST.MF") || n.startsWith("META-INF/") && (n.endsWith(".SF") || n.endsWith(".DSA") || n.endsWith(".RSA") || n.endsWith(".EC"));
	}

	private static byte[] readAll(java.io.InputStream in) throws IOException {
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		byte[] buf = new byte[65536];
		int n;
		while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
		return out.toByteArray();
	}

	public Collection<ClassNode> classes() {
		return classes.values();
	}

	public Map<String, ClassNode> classMap() {
		return classes;
	}

	/**
	 * The name every class of the input gets.
	 *
	 * @param defaultPackage package for classes of the default package the mappings do not name (for example
	 *                       "net/minecraft/src/"), or null to keep them there
	 */
	public void mapClasses(String defaultPackage) {
		for (String n : classes.keySet()) {
			String m = mappings.classes.get(n);
			if (m == null && defaultPackage != null && n.indexOf('/') < 0) m = defaultPackage + n;
			if (m != null && !m.equals(n)) classMap.put(n, m);
		}
	}

	/** Sets the target name of a class the mappings do not name (reobfuscation of new classes). */
	public void putClass(String from, String to) {
		classMap.put(from, to);
	}

	public String mappedName(String cls) {
		return classMap.getOrDefault(cls, cls);
	}

	// ---- member lookup through the hierarchy ----

	private String declaring(String owner, String key, boolean field, Set<String> seen) {
		if (owner == null || !seen.add(owner)) return null;
		ClassNode c = classes.get(owner);
		if (c == null) return null;            // a library class: its members are not in the mappings
		if (field) {
			for (FieldNode f : c.fields) if (key.equals(f.name + ":" + f.desc)) return owner;
		} else {
			for (MethodNode m : c.methods) if (key.equals(m.name + m.desc)) return owner;
		}
		String r = declaring(c.superName, key, field, seen);
		if (r != null) return r;
		for (String i : c.interfaces) {
			r = declaring(i, key, field, seen);
			if (r != null) return r;
		}
		return null;
	}

	private final Remapper remapper = new Remapper() {
		@Override
		public String map(String internalName) {
			return classMap.getOrDefault(internalName, internalName);
		}

		@Override
		public String mapFieldName(String owner, String name, String desc) {
			String o = declaring(owner, name + ":" + desc, true, new HashSet<>());
			if (o == null) return name;
			return mappings.fields.getOrDefault(MappingSet.fieldKey(o, name, desc), name);
		}

		@Override
		public String mapMethodName(String owner, String name, String desc) {
			if (name.startsWith("<") || owner.startsWith("[")) return name;
			String o = declaring(owner, name + desc, false, new HashSet<>());
			if (o == null) return name;
			return mappings.methods.getOrDefault(MappingSet.methodKey(o, name, desc), name);
		}

		@Override
		public String mapRecordComponentName(String owner, String name, String desc) {
			return mapFieldName(owner, name, desc);
		}
	};

	private static final String LAMBDA_FACTORY = "java/lang/invoke/LambdaMetafactory";

	/** A lambda names the method of the interface it implements: rename it like a call of that method. */
	private static final class LambdaAwareClassRemapper extends ClassRemapper {
		LambdaAwareClassRemapper(ClassNode out, Remapper remapper) {
			super(Opcodes.ASM9, out, remapper);
		}

		@Override
		protected MethodVisitor createMethodRemapper(MethodVisitor mv) {
			return new MethodRemapper(api, mv, remapper) {
				@Override
				public void visitInvokeDynamicInsn(String name, String desc, Handle bsm, Object... args) {
					if (bsm.getOwner().equals(LAMBDA_FACTORY) && args.length > 0 && args[0] instanceof Type) {
						String itf = Type.getReturnType(desc).getInternalName();
						name = remapper.mapMethodName(itf, name, ((Type) args[0]).getDescriptor());
					}
					super.visitInvokeDynamicInsn(name, desc, bsm, args);
				}
			};
		}
	}

	/**
	 * Renames every class. With attributes, puts back signatures, inner classes, throws lists and variable tables.
	 *
	 * @return the renamed classes by their new names
	 */
	public Map<String, ClassNode> remap() {
		Map<String, ClassNode> out = new LinkedHashMap<>();
		for (ClassNode o : classes.values()) {
			ClassNode n = new ClassNode();
			o.accept(new LambdaAwareClassRemapper(n, remapper));
			for (int i = 0; i < n.methods.size(); i++) names(o, o.methods.get(i), n, n.methods.get(i));
			if (attributes != null) restore(n);
			out.put(n.name, n);
		}
		return out;
	}

	/** Parameter and local variable names: a variable table, or MethodParameters for a method without code. */
	private void names(ClassNode oc, MethodNode om, ClassNode c, MethodNode m) {
		String key = MappingSet.methodKey(oc.name, om.name, om.desc);
		Map<Integer, String> params = mappings.params.get(key);
		List<MappingSet.Local> locals = mappings.locals(key);
		if (params == null && locals.isEmpty()) return;
		boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
		Type[] args = Type.getArgumentTypes(m.desc);
		if (m.instructions.size() == 0) {
			m.parameters = new ArrayList<>();
			for (int i = 0, slot = isStatic ? 0 : 1; i < args.length; slot += args[i].getSize(), i++)
				m.parameters.add(new ParameterNode(params == null ? null : params.get(slot), 0));
			return;
		}
		List<ClassAttributes.Variable> rows = attributes == null ? new ArrayList<>() : attributes.variables(MappingSet.methodKey(c.name, m.name, m.desc));
		List<AbstractInsnNode> real = new ArrayList<>();
		for (AbstractInsnNode n : m.instructions) if (n.getOpcode() >= 0) real.add(n);
		LabelNode[] at = new LabelNode[real.size() + 1];
		m.localVariables = new ArrayList<>();
		if (!isStatic) m.localVariables.add(new LocalVariableNode("this", "L" + c.name + ";", null, label(m, real, at, 0), label(m, real, at, real.size()), 0));
		for (int i = 0, slot = isStatic ? 0 : 1; i < args.length; slot += args[i].getSize(), i++) {
			String name = params == null ? null : params.get(slot);
			if (name == null) continue;
			ClassAttributes.Variable v = row(rows, slot, 0);
			m.localVariables.add(new LocalVariableNode(name, v != null ? v.descriptor : args[i].getDescriptor(), v != null ? v.signature : null,
					label(m, real, at, 0), label(m, real, at, real.size()), slot));
		}
		for (MappingSet.Local l : locals) {
			ClassAttributes.Variable v = row(rows, l.lvIndex, l.startOpIdx);
			if (v == null || l.startOpIdx > real.size()) {
				untypedVariables++;
				continue;
			}
			int end = Math.max(l.startOpIdx, Math.min(v.endOpIdx, real.size()));
			m.localVariables.add(new LocalVariableNode(l.name, v.descriptor, v.signature, label(m, real, at, l.startOpIdx), label(m, real, at, end), l.lvIndex));
		}
	}

	private static ClassAttributes.Variable row(List<ClassAttributes.Variable> rows, int lvIndex, int start) {
		for (ClassAttributes.Variable v : rows) if (v.lvIndex == lvIndex && v.startOpIdx == start) return v;
		return null;
	}

	/** A label in front of the real instruction at index i (i == size: after the last one). */
	private static LabelNode label(MethodNode m, List<AbstractInsnNode> real, LabelNode[] at, int i) {
		if (at[i] == null) {
			at[i] = new LabelNode();
			if (i < real.size()) m.instructions.insertBefore(real.get(i), at[i]);
			else m.instructions.add(at[i]);
		}
		return at[i];
	}

	/** Signatures, throws lists, InnerClasses and EnclosingMethod from the attributes. */
	private void restore(ClassNode c) {
		String s = attributes.signatures.get("c|" + c.name + "||");
		if (s != null) c.signature = s;
		for (FieldNode f : c.fields) {
			s = attributes.signatures.get("f|" + c.name + "|" + f.name + "|" + f.desc);
			if (s != null) f.signature = s;
		}
		for (MethodNode m : c.methods) {
			s = attributes.signatures.get("m|" + c.name + "|" + m.name + "|" + m.desc);
			if (s != null) m.signature = s;
			String[] e = attributes.exceptions.get(MappingSet.methodKey(c.name, m.name, m.desc));
			if (e != null) {
				m.exceptions = new ArrayList<>();
				for (String x : e) m.exceptions.add(x);
			}
		}
		String[] e = attributes.enclosingMethods.get(c.name);
		if (e != null) {
			c.outerClass = e[0];
			c.outerMethod = e[1].isEmpty() ? null : e[1];
			c.outerMethodDesc = e[2].isEmpty() ? null : e[2];
		}
		if (attributes.innerClasses.isEmpty()) return;
		// this class's own entry, its outer chain, and its direct nested classes
		Set<String> want = new LinkedHashSet<>();
		for (String n = c.name; attributes.innerClasses.containsKey(n); n = outerOf(n)) want.add(n);
		for (String n : attributes.innerClasses.keySet()) if (outerOf(n).equals(c.name)) want.add(n);
		Map<String, InnerClassNode> entries = new LinkedHashMap<>();
		for (InnerClassNode i : c.innerClasses) entries.put(i.name, i);
		for (String n : want) {
			String[] i = attributes.innerClasses.get(n);
			entries.put(n, new InnerClassNode(n, i[0].isEmpty() ? null : i[0], i[1].isEmpty() ? null : i[1], Integer.parseInt(i[2])));
		}
		c.innerClasses = new ArrayList<>(entries.values());
	}

	private String outerOf(String inner) {
		String o = attributes.innerClasses.get(inner)[0];
		return o.isEmpty() ? inner.substring(0, inner.lastIndexOf('$')) : o;
	}

	/** Writes classes and the files read with them to a jar. */
	public void write(Map<String, ClassNode> out, Path jar, Consumer<ClassNode> each) throws IOException {
		Files.createDirectories(jar.toAbsolutePath().getParent());
		try (OutputStream os = Files.newOutputStream(jar); JarOutputStream j = new JarOutputStream(os)) {
			Manifest mf = new Manifest();
			mf.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
			j.putNextEntry(new JarEntry("META-INF/MANIFEST.MF"));
			mf.write(j);
			j.closeEntry();
			for (ClassNode n : out.values()) {
				if (each != null) each.accept(n);
				ClassWriter cw = new ClassWriter(0);
				n.accept(cw);
				j.putNextEntry(new JarEntry(n.name + ".class"));
				j.write(cw.toByteArray());
				j.closeEntry();
			}
			for (Map.Entry<String, byte[]> r : resources.entrySet()) {
				j.putNextEntry(new JarEntry(r.getKey()));
				j.write(r.getValue());
				j.closeEntry();
			}
		}
	}
}

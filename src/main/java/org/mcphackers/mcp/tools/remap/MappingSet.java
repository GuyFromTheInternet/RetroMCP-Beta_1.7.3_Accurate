package org.mcphackers.mcp.tools.remap;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import net.fabricmc.mappingio.MappingReader;
import net.fabricmc.mappingio.tree.MappingTree;
import net.fabricmc.mappingio.tree.MappingTreeView;
import net.fabricmc.mappingio.tree.MemoryMappingTree;

/**
 * Names of one mapping file in one direction (for example official -> named): classes, fields, methods, and the parameters
 * and local variables of methods. Member keys use the source namespace: {@code owner.name:desc} for a field,
 * {@code owner.name(desc)} for a method.
 */
public final class MappingSet {
	public final Map<String, String> classes = new HashMap<>();
	public final Map<String, String> fields = new HashMap<>();
	public final Map<String, String> methods = new HashMap<>();
	/** method key -> local variable index -> parameter name */
	public final Map<String, Map<Integer, String>> params = new HashMap<>();
	/** method key -> local variables (tiny v2 "v" lines) */
	public final Map<String, List<Local>> locals = new HashMap<>();

	public static final class Local {
		public final int lvIndex, startOpIdx;
		public final String name;

		Local(int lvIndex, int startOpIdx, String name) {
			this.lvIndex = lvIndex;
			this.startOpIdx = startOpIdx;
			this.name = name;
		}
	}

	public static String fieldKey(String owner, String name, String desc) {
		return owner + "." + name + ":" + desc;
	}

	public static String methodKey(String owner, String name, String desc) {
		return owner + "." + name + desc;
	}

	/**
	 * @param file     a mapping file mapping-io can read (tiny v1/v2, ...)
	 * @param from     source namespace, as named in the file
	 * @param to       target namespace
	 */
	public static MappingSet read(Path file, String from, String to) throws IOException {
		MemoryMappingTree tree = new MemoryMappingTree();
		MappingReader.read(file, tree);
		int src = tree.getNamespaceId(from), dst = tree.getNamespaceId(to);
		if (src == MappingTreeView.NULL_NAMESPACE_ID || dst == MappingTreeView.NULL_NAMESPACE_ID) {
			throw new IOException(file + " has no namespace " + (src == MappingTreeView.NULL_NAMESPACE_ID ? from : to)
					+ " (it has " + tree.getSrcNamespace() + ", " + String.join(", ", tree.getDstNamespaces()) + ")");
		}
		MappingSet set = new MappingSet();
		for (MappingTree.ClassMapping c : tree.getClasses()) {
			String owner = c.getName(src);
			if (owner == null) continue;            // the class is not in the source namespace (for example server only)
			String named = c.getName(dst);
			if (named != null) set.classes.put(owner, named);
			for (MappingTree.FieldMapping f : c.getFields()) {
				String a = f.getName(src), b = f.getName(dst), desc = f.getDesc(src);
				if (a != null && b != null && desc != null) set.fields.put(fieldKey(owner, a, desc), b);
			}
			for (MappingTree.MethodMapping m : c.getMethods()) {
				String a = m.getName(src), b = m.getName(dst), desc = m.getDesc(src);
				if (a == null || desc == null) continue;
				String key = methodKey(owner, a, desc);
				if (b != null) set.methods.put(key, b);
				for (MappingTree.MethodArgMapping p : m.getArgs()) {
					String n = p.getName(dst);
					if (n != null && p.getLvIndex() >= 0) set.params.computeIfAbsent(key, k -> new HashMap<>()).put(p.getLvIndex(), n);
				}
				for (MappingTree.MethodVarMapping v : m.getVars()) {
					String n = v.getName(dst);
					if (n != null && v.getLvIndex() >= 0 && v.getStartOpIdx() >= 0)
						set.locals.computeIfAbsent(key, k -> new ArrayList<>()).add(new Local(v.getLvIndex(), v.getStartOpIdx(), n));
				}
			}
		}
		return set;
	}

	public List<Local> locals(String methodKey) {
		return locals.getOrDefault(methodKey, Collections.emptyList());
	}
}

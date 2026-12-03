package org.mcphackers.mcp.tools.remap;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The parts of a class file that obfuscation took away and that a tiny file has no place for: generic signatures, inner
 * classes, enclosing methods, throws lists, and the variable tables (slot, range, type) for the parameters and local
 * variables the tiny file names. All names are in the named namespace.
 *
 * <pre>
 * SIG    c|f|m  owner  name  desc  signature
 * INNER  inner  outer  simple name  access flags          ("" for an anonymous or local class)
 * ENCL   inner  owner  method  desc
 * EXC    owner  name  desc  exceptions                    (comma separated)
 * LVT    owner  name  desc  lvIndex  startOpIdx  endOpIdx  descriptor  signature
 * </pre>
 * Instruction indexes count real instructions only, as in tiny v2.
 */
public final class ClassAttributes {
	/** "c|owner||" , "f|owner|name|desc", "m|owner|name|desc" -> signature */
	public final Map<String, String> signatures = new HashMap<>();
	/** inner class -> {outer, simple name, access} */
	public final Map<String, String[]> innerClasses = new LinkedHashMap<>();
	/** inner class -> {owner, method name, method desc} */
	public final Map<String, String[]> enclosingMethods = new HashMap<>();
	/** method key -> exceptions */
	public final Map<String, String[]> exceptions = new HashMap<>();
	/** method key -> variable table rows */
	public final Map<String, List<Variable>> variables = new HashMap<>();

	public static final class Variable {
		public final int lvIndex, startOpIdx, endOpIdx;
		public final String descriptor, signature;

		Variable(int lvIndex, int startOpIdx, int endOpIdx, String descriptor, String signature) {
			this.lvIndex = lvIndex;
			this.startOpIdx = startOpIdx;
			this.endOpIdx = endOpIdx;
			this.descriptor = descriptor;
			this.signature = signature.isEmpty() ? null : signature;
		}
	}

	public static ClassAttributes read(Path file) throws IOException {
		ClassAttributes a = new ClassAttributes();
		try (BufferedReader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
			String line;
			int n = 0;
			while ((line = r.readLine()) != null) {
				n++;
				if (line.isEmpty() || line.startsWith("#")) continue;
				String[] p = line.split("\t", -1);
				try {
					switch (p[0]) {
						case "SIG":
							a.signatures.put(p[1] + "|" + p[2] + "|" + p[3] + "|" + p[4], p[5]);
							break;
						case "INNER":
							a.innerClasses.put(p[1], new String[]{p[2], p[3], p[4]});
							break;
						case "ENCL":
							a.enclosingMethods.put(p[1], new String[]{p[2], p[3], p[4]});
							break;
						case "EXC":
							a.exceptions.put(MappingSet.methodKey(p[1], p[2], p[3]), p[4].split(","));
							break;
						case "LVT":
							a.variables.computeIfAbsent(MappingSet.methodKey(p[1], p[2], p[3]), k -> new ArrayList<>())
									.add(new Variable(Integer.parseInt(p[4]), Integer.parseInt(p[5]), Integer.parseInt(p[6]), p[7], p[8]));
							break;
						default:
							throw new IOException("unknown row " + p[0]);
					}
				} catch (RuntimeException e) {
					throw new IOException(file + " line " + n + ": " + e, e);
				}
			}
		}
		return a;
	}

	public List<Variable> variables(String methodKey) {
		return variables.getOrDefault(methodKey, Collections.emptyList());
	}
}

# RetroMCP: accurate Beta 1.7.3

A fork of [RetroMCP-Java](https://github.com/MCPHackers/RetroMCP-Java) that decompiles Minecraft Beta 1.7.3, client and
server, with the names of [Beta_1.7.3_Accurate](https://github.com/GuyFromTheInternet/Beta_1.7.3_Accurate):

* Classes, fields and methods use Mojang's names wherever Mojang's own development jar has them. Every other name is inferred
  the way 2011 code was written, and the mappings project cites the evidence for each one. No community mappings are used.
* Every parameter and every local variable has a name and its generic type: client 8,011 parameters and 7,427 locals,
  server 5,495 and 4,394. There are no `var12` or `p_1234_`.
* Generic signatures, inner classes, enclosing methods and `throws` lists are restored.
* The decompiled source compiles without errors to the same bytecode as the mappings project's verified source. Every class
  is compared byte for byte (`javac -g:none`).
* Reobfuscation maps everything back to the original names. A build of changed classes runs in place of the original jar.

## Using

1. Install JDK 17 or newer to run RetroMCP. Vineflower, the decompiler, needs 17. The game itself does not run on it: it
   runs on Java 8, as it was made to (see "The Java the game runs on").
2. Download `RetroMCP-Java-CLI.jar` from [Releases](https://github.com/GuyFromTheInternet/RetroMCP-Beta_1.7.3_Accurate/releases),
   put it in an empty folder and run it there:

   ```
   java -jar RetroMCP-Java-CLI.jar setup b1.7.3
   java -jar RetroMCP-Java-CLI.jar decompile client
   java -jar RetroMCP-Java-CLI.jar decompile server
   ```

   `setup` downloads the client, libraries, sounds and the Java 8 the game runs on from Mojang, and the server jar (which
   Mojang no longer hosts) from the Omniarchive vault. Everything is checked against its SHA-1. The source ends up in `minecraft/src` and
   `minecraft_server/src`.
3. Change the code, then use the usual tasks: `recompile`, `start client`, `start server`, `reobfuscate`,
   `build [-fullbuild]`, `start <side> -runbuild [-fullbuild]`, `createpatch`, `updatemd5`.

   With `-fullbuild`, `build/minecraft.jar` is the original jar with your classes in it. Without it, `build/minecraft.zip`
   holds only your classes.

The GUI (`RetroMCP-Java-GUI.jar`) is built from the same code. It has not been tested as thoroughly as the CLI, which every
check below runs.

## What is different from RetroMCP

| | RetroMCP | this fork |
|---|---|---|
| Versions | list from mcphackers.org (`versionsV3`) | b1.7.3 only, bundled in the jar (`src/main/resources/accurate/versions.json`, data from `data/b1.7.3/`) |
| Decompiler | MCPHackers' Fernflower fork | [Vineflower](https://github.com/Vineflower/vineflower) 1.12.0 |
| Remapping | RDI, which loses parameter and local names | own remapper, `tools/remap/` |
| Mappings | `conf/mappings.tiny` | `conf/<side>.tiny`: Tiny v2, `official` → `named`, with `p` and `v` lines for every variable. `conf/<side>.attributes.tsv` carries what Tiny has no place for: generic signatures, inner classes, enclosing methods, throws lists, and the variable tables (slot, range, type) that go with the `p` and `v` lines. Without these files, `conf/mappings.tiny` is read as before. |
| Patches | many per version | `conf/<side>.patch`: the 4 client files and 2 server files where Vineflower's output does not compile or compiles to other bytecode |
| Recompile target | the JDK's default | `-source=8`, the bytecode the patches are checked against |
| Line endings of the source | the system's: CRLF on Windows, LF elsewhere | LF on every system (Vineflower's `new-line-separator=1`). Patching and `createpatch` follow that option, so patched files and new patches match the rest; set it to 0 for CRLF. |
| Java the game runs on | the Java that runs RetroMCP | Mojang's Java 8, downloaded by `setup` (see below) |
| Starting the client | LaunchWrapper | RetroMCP's applet launcher (`src/launcher`, compiled for Java 8). Sounds and music go to `game/resources/<name>`, where b1.7.3 looks for them. |
| `-runbuild` without a build | starts the unchanged game | stops with a message |
| Merged workspaces | yes | not yet. Decompile the client and the server on their own. |

### The Java the game runs on

b1.7.3 was made for Java 8 and older, and newer Java changes how it looks. Java 9+ scales windows with the display
scaling of Windows, and LWJGL 2 does not, so on a scaled display the picture is smaller than the window with white bars
around it. That is measured here: at 115% scaling, the GL area covers 76% of the window on Java 17 and all of it on Java 8.

So the game runs on Java 8, the way Mojang's own launcher runs it today:

* **The runtime.** The version JSON names the runtime (`"javaVersion": jre-legacy`, Java 8). `setup` downloads it from
  Mojang's runtime index into `libraries/runtime/jre-legacy`, checking each file against Mojang's SHA-1. Mojang has it
  for Windows, Linux and Intel Macs.
* **Your own Java.** `-gamejava=<Java home>` runs the game on a Java you choose. Where there is no runtime (Apple
  Silicon), the game runs on RetroMCP's Java with a warning.
* **No LaunchWrapper.** The client is started by RetroMCP's own applet launcher, not Mojang's LaunchWrapper. LaunchWrapper
  parses `net.minecraft.client.Minecraft` with ASM 4, which reads class files up to Java 7, and javac 17 writes Java 8 ones
  at the least. For the same reason, Mojang's launcher cannot start a jar from this fork in which `Minecraft.java` was
  changed. Other changed classes are fine there.

### Reobfuscation

* **Same remapper, backwards.** Members are resolved up the class hierarchy, so a method that a subclass inherits gets the
  name of the method it overrides.
* **The build takes whole source files.** When any class of a file changes, the file's other classes go in with it: its
  inner and anonymous classes and their synthetic accessors. javac numbers anonymous classes by their order in the file,
  and the mappings number them the same way.
* **Access is fixed for the obfuscated packages** (`tools/remap/AccessFixer`). The obfuscator moved most classes into the
  default package and made public whatever another package used. javac makes its own anonymous classes, their
  constructors and its accessors package-private, so the anonymous classes of `net.minecraft.client.Minecraft` and
  `net.minecraft.server.MinecraftServer` would fail with `IllegalAccessError` once back in the default package. Every class
  and member gets at least the original's access. Anything a class going into the build uses from another package becomes
  public, and the class that declares it goes into the build too.
* **A new class goes to the obfuscated package that most classes of its named package went to.** Upstream used the wrong
  side of the map here.

### Removed

* **GL constants in the source.** The replacement of GL magic numbers with `GL11.GL_*` needed RDI.
* **Javadoc from mappings.**
* **The updater.** It pointed at upstream's releases.
* **The "guess generics" option.** The real signatures are in the attributes file.

## Checks

The data in `data/b1.7.3/` is written by `scripts/export_retromcp.py` in the mappings project. It does not trust this fork
to get things right, so it checks:

1. It builds this fork and runs `setup`, `decompile`, `recompile` and `reobfuscate` in a workspace of its own
   (`work/retromcp`).
2. **Patches.** The fork's raw decompile is compared with the project's verified source token by token. A change goes into
   the patch only when the file compiles to other bytecode without it. That leaves 18 changes on the client and 8 on the
   server. Line breaks, and casts made unneeded by the variables' generic types, stay as Vineflower wrote them.
3. **Decompile with the patches.** No compile errors, and every class compiles to the same bytes as the project's
   `src/<side>`: 678 client classes and 444 server classes.
4. **Reobfuscation of the unchanged source.** Nothing goes into a build. Every class and member has its original name.
   Every class, field and method reference resolves and passes the JVM's access check, with the reobfuscated classes in
   place of the original's (`scripts/java/ReobfCheck.java`).
5. **A changed method in `Minecraft` and `MinecraftServer`.** Exactly the classes of that file go into the build, and the
   original jar with them passes the same check.

Tested by hand on top of that: RetroMCP on JDK 17, the game on Mojang's Java 8, Windows at 115% display scaling.

* `start client` and `start server` from the decompiled source. The client's GL area fills its window; the sizes of
  both were measured.
* A changed `Minecraft` and `MinecraftServer` built with `build -fullbuild` and started with `start -runbuild -fullbuild`:
  the server reached "Done" with the changed message, and the client printed its changed line and kept running.

## Making the data again

The mappings project writes it. Keep that project next to this one, or pass this fork's folder:

```
python scripts/export_retromcp.py [path to this fork]           # write data/b1.7.3/
python scripts/export_retromcp.py [path to this fork] --check   # exit 1 when data/b1.7.3/ is not current
```

`scripts/regenerate.py` there runs it as its last step. Then `gradlew build` here zips `data/b1.7.3/` into the jar
(task `accurateData`).

## Options worth knowing

* `-patch=false` leaves the patches out. You will then see the compile errors they fix: 6 per side, all in the
  `MobSpawner` spawn loop.
* `-stripgenerics` drops the variable tables too, so every variable is called `varN` again.
* `-resources` copies the jar's resources (textures, lang files) into the source folder.
* `-gamejava=<Java home>` runs the game on that Java instead of the one `setup` downloaded.
* `-runargs=-Xms512M,-Xmx1G` sets the game's JVM arguments (comma separated).

## Building

```
gradlew build
```

This writes `build/libs/RetroMCP-CLI-all.jar` and `build/libs/RetroMCP-GUI-all.jar` (the release jars, renamed), and needs
JDK 17. Publishing a release on GitHub builds and attaches them (`.github/workflows/publish.yml`).

## Credits and licenses

* RetroMCP-Java by MCPHackers, MIT ([LICENSE](LICENSE)). The original MCP credits are in [MCP-CREDITS.TXT](MCP-CREDITS.TXT).
* Vineflower, Apache-2.0. mapping-io (FabricMC), Apache-2.0. ASM, BSD-3-Clause.
* The names: [Beta_1.7.3_Accurate](https://github.com/GuyFromTheInternet/Beta_1.7.3_Accurate).
* Minecraft is Mojang's. This repository holds names and small patches; `setup` downloads the game itself.

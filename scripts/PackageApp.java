import java.io.IOException;
import java.io.OutputStream;
import java.lang.module.ModuleFinder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Properties;
import java.util.Random;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Run with JDK 25 from the repository root after wrapper verification on this OS and CPU. */
final class PackageApp {
    private static final Path DESKTOP = Path.of("footprint-desktop"); // Maven module containing the application
    private static final Path TARGET = DESKTOP.resolve("target"); // Build output and app image staging
    private static final Path LIB = TARGET.resolve("dependency"); // Runtime dependencies
    private static final Path DIST = TARGET.resolve("dist"); // Verified release archives
    private static final Path MANIFEST = DIST.resolve("SHA256SUMS.txt"); // Checksums for the release archives
    private static final Path ICON = DESKTOP.resolve("src/main/packaging"); // Source artwork for jpackage
    private static final List<String> JAVAFX = List.of("base", "graphics", "controls"); // Linked JavaFX modules

    private static final boolean WINDOWS = System.getProperty("os.name").startsWith("Windows"); // Windows launcher
    private static final boolean MAC = System.getProperty("os.name").startsWith("Mac"); // macOS bundle
    private static final String OS = WINDOWS ? "windows" : MAC ? "macos" : "linux"; // Archive platform name

    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 25) {
            throw new IllegalStateException("Use JDK 25.");
        }
        boolean combine = args.length == 1 && args[0].equals("--checksums");
        boolean smokeOnly = args.length == 2 && args[1].equals("--smoke");
        if (args.length > 1 && !smokeOnly) {
            throw new IllegalArgumentException(
                    "Usage: java scripts/PackageApp.java [--checksums | target [--smoke]]");
        }
        if (!WINDOWS && !MAC && !System.getProperty("os.name").equals("Linux")) {
            throw new IllegalStateException("Unsupported operating system.");
        }
        String cpu = switch (System.getProperty("os.arch")) {
            case "amd64", "x86_64" -> "x64";
            case "arm64", "aarch64" -> "arm64";
            default -> System.getProperty("os.arch");
        };
        String platform = OS + "-" + cpu;
        if (!combine && args.length > 0 && !args[0].equals(platform)) {
            throw new IllegalStateException("Expected " + args[0] + " but the JDK is " + platform);
        }
        Properties props = new Properties();
        try (var in = Files.newInputStream(TARGET.resolve("maven-archiver/pom.properties"))) {
            props.load(in);
        }
        var version = Version.parse(props.getProperty("version", ""));
        if (combine) {
            combinedChecksums(version);
            return;
        }
        System.out.println("Packaging " + platform + " with " + Runtime.version());
        Path stage = Files.createTempDirectory(TARGET, "bundle.");
        try {
            Path image = buildImage(stage, version, platform);
            if (smokeOnly) {
                smokeTest(image);
            } else if (args.length > 0) {
                archive(image, version, platform);
            }
            showApp(image);
        } catch (Exception failure) {
            if (!current(stage)) {
                removeStage(stage);
            }
            throw failure;
        }
        retainBuilds(stage, platform);
    }

    record Version(String project, String release) {
        private static final String FORMAT = "[0-9]+\\.[0-9]+\\.[0-9]+(?:-SNAPSHOT)?"; // Maven version
        private static final Pattern PREFIX = Pattern.compile("footprint-(" + FORMAT + ")-"); // Archive prefix

        static Version parse(String project) throws IOException {
            if (!project.matches(FORMAT)) {
                throw new IOException("Expected a project version such as 1.0.0 or 1.0.0-SNAPSHOT");
            }
            return new Version(project, project.split("-", 2)[0]);
        }

        // A release and its snapshot share the numeric prefix. Check the entire Maven version.
        boolean matchesArchive(Path archive) {
            var prefix = PREFIX.matcher(archive.getFileName().toString());
            return prefix.lookingAt() && project.equals(prefix.group(1));
        }

        Path desktopJar() {
            return TARGET.resolve("footprint-desktop-" + project + ".jar");
        }

        Path coreJar() {
            return LIB.resolve("footprint-core-" + project + ".jar");
        }
    }

    private static Path buildImage(Path stage, Version version, String platform) throws Exception {
        Path input = Files.createDirectory(stage.resolve("input"));
        Files.copy(version.desktopJar(), input.resolve("desktop.jar"));
        Files.copy(version.coreJar(), input.resolve("core.jar"));
        String jpackage = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "jpackage.exe" : "jpackage")
                .toString();
        var command = new ArrayList<>(List.of(jpackage, "--name", "Footprint", "--type", "app-image",
                "--app-version", version.release, "--java-options", "-Dfootprint.version=" + version.project,
                "--dest", stage.toString(), "--input", input.toString(), "--main-jar", "desktop.jar",
                "--main-class", "footprint.desktop.FootprintApp", "--icon", icon(stage).toString(),
                "--java-options", "--enable-native-access=javafx.graphics,ALL-UNNAMED", "--add-modules",
                "javafx.controls"));
        var javafx = ModuleFinder.ofSystem();
        if (javafx.find("javafx.controls").isEmpty()) {
            Path modules = stage.resolve("modules");
            stageOpenJfx(modules, platform);
            javafx = ModuleFinder.of(modules);
            command.addAll(List.of("--module-path", modules.toString()));
        }
        // Linking the runtime and compressing it can each take several minutes under emulation.
        run(new ProcessBuilder(command).inheritIO(), 900);
        Path image = stage.resolve(MAC ? "Footprint.app" : "Footprint");
        Path runtime = image.resolve(MAC ? "Contents/runtime/Contents/Home" : WINDOWS ? "runtime" : "lib/runtime");
        Path legal = runtime.resolve("legal");
        Path footprint = Files.createDirectories(legal.resolve("footprint.desktop"));
        Files.copy(Path.of("LICENSE"), footprint.resolve("LICENSE"));
        copyOpenJfxNotices(legal, javafx);
        if (MAC) {
            // Seal the completed bundle after adding the notices to its runtime.
            var sign = new ProcessBuilder("codesign", "--force", "--deep", "--sign", "-", image.toString());
            var verify = new ProcessBuilder("codesign", "--verify", "--deep", "--strict", image.toString());
            run(sign.inheritIO(), 300);
            run(verify.inheritIO(), 300);
        }
        return image;
    }

    private static void stageOpenJfx(Path modules, String platform) throws IOException {
        String classifier = switch (platform) {
            case "windows-x64" -> "win";
            case "linux-x64" -> "linux";
            case "linux-arm64" -> "linux-aarch64";
            case "macos-x64" -> "mac";
            case "macos-arm64" -> "mac-aarch64";
            default -> throw new IllegalStateException(
                    "Use a native JDK 25 with JavaFX and the jdk-fx Maven profile.");
        };
        Files.createDirectory(modules);
        for (String module : JAVAFX) {
            try (var jars = Files.newDirectoryStream(LIB, "javafx-" + module + "-*-" + classifier + ".jar")) {
                var found = jars.iterator();
                if (!found.hasNext()) {
                    throw new IOException("Missing " + module + " for " + classifier);
                }
                Path jar = found.next();
                if (found.hasNext()) {
                    throw new IOException("Stale dependencies. Run a clean build.");
                }
                Files.copy(jar, modules.resolve(jar.getFileName()));
            }
        }
    }

    // Maven JARs omit the SDK's legal files. Use the version in each linked module's descriptor.
    private static void copyOpenJfxNotices(Path legal, ModuleFinder finder) throws IOException {
        for (String module : JAVAFX) {
            String name = "javafx." + module;
            Path destination = Files.createDirectories(legal.resolve(name));
            // Preserve notices supplied by a JDK with JavaFX built in.
            if (Files.isRegularFile(destination.resolve("LICENSE"))) {
                continue;
            }
            var descriptor = finder.find(name).orElseThrow().descriptor();
            var version = descriptor.version().orElseThrow(() -> new IOException("Missing version for " + name));
            Path notices = Path.of("packaging", "openjfx-" + version);
            for (String file : List.of("LICENSE", "ADDITIONAL_LICENSE_INFO", "ASSEMBLY_EXCEPTION")) {
                Files.copy(notices.resolve(file), destination.resolve(file));
            }
            if (module.equals("graphics")) {
                for (String file : List.of("jpeg_fx.md", "mesa3d.md", "pipewire.md")) {
                    Files.copy(notices.resolve(file), destination.resolve(file));
                }
            }
        }
    }

    private static void smokeTest(Path image) throws Exception {
        Path launcher = image
                .resolve(WINDOWS ? "Footprint.exe" : MAC ? "Contents/MacOS/Footprint" : "bin/Footprint");
        // The build creates the fixture outside the app image. The packaged scanner only reads metadata.
        Path fixture = Files.createDirectory(image.resolveSibling("fixture")).toRealPath();
        byte[] data = new byte[8192];
        new Random(1).nextBytes(data);
        Files.write(fixture.resolve("sample.dat"), data, StandardOpenOption.CREATE_NEW);
        Path log = image.resolveSibling("smoke.log");
        var launch = new ProcessBuilder(launcher.toAbsolutePath().toString(), "--smoke-test",
                "--fixture=" + fixture);
        run(launch.inheritIO().redirectOutput(log.toFile()), 300);
        try (var lines = Files.lines(log)) {
            if (lines.noneMatch("FOOTPRINT_SMOKE_OK"::equals)) {
                throw new IOException("Launcher exited before the scanner and demo checks completed.");
            }
        }
        System.out.println("Packaged scanner and demo passed.");
    }

    private static void archive(Path image, Version version, String platform) throws Exception {
        Path stage = image.getParent();
        Files.createDirectories(DIST);
        String name = "footprint-" + version.project + "-" + platform + (WINDOWS ? ".zip" : ".tar.gz");
        Path archive = stage.resolve(name);
        if (WINDOWS) {
            try (var zip = new ZipOutputStream(Files.newOutputStream(archive));
                    var files = Files.walk(image)) {
                for (Path file : files.filter(Files::isRegularFile).toList()) {
                    zip.putNextEntry(new ZipEntry(stage.relativize(file).toString().replace('\\', '/')));
                    Files.copy(file, zip);
                    zip.closeEntry();
                }
            }
        } else {
            run(new ProcessBuilder("tar", "-czf", archive.toString(), "-C", stage.toString(),
                    image.getFileName().toString()).inheritIO(), 900);
        }
        verifyArchive(archive, version, true);
        publish(archive);
        System.out.println("Verified archive: " + DIST.resolve(name));
    }

    // Only the native packaging job launches the app. A checksum set can include other platforms.
    private static void verifyArchive(Path archive, Version version, boolean launch) throws Exception {
        Path unpacked = Files.createTempDirectory(TARGET, "verify.");
        try {
            Path image = ArchiveVerifier.extractAndVerify(archive, version, unpacked);
            if (launch) {
                smokeTest(image);
            }
        } finally {
            removeStage(unpacked);
        }
    }

    private static void combinedChecksums(Version version) throws Exception {
        var files = new TreeSet<Path>();
        try (var archives = Files.newDirectoryStream(DIST, "footprint-*.{tar.gz,zip}")) {
            for (var archive : archives) {
                if (!version.matchesArchive(archive) || !Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                verifyArchive(archive, version, false);
                files.add(archive);
            }
        }
        if (files.isEmpty()) {
            throw new IOException("No Footprint archives for " + version.project + " in " + DIST);
        }
        Path manifest = Files.createTempFile(DIST, "SHA256SUMS.", ".tmp");
        try {
            writeChecksums(files, manifest);
            replace(manifest, MANIFEST);
        } finally {
            Files.deleteIfExists(manifest);
        }
    }

    private static void writeChecksums(Collection<Path> files, Path manifest) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        var lines = new ArrayList<String>();
        for (var archive : files) {
            try (var input = new DigestInputStream(Files.newInputStream(archive), digest)) {
                input.transferTo(OutputStream.nullOutputStream());
            }
            lines.add(HexFormat.of().formatHex(digest.digest()) + "  " + archive.getFileName());
        }
        Files.write(manifest, lines);
    }

    private static void replace(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    // Commit the manifest last. Keep the old archive outside the build directory
    // so even a failed rollback cannot lose it during build cleanup.
    private static void publish(Path archive) throws Exception {
        Path manifest = archive.resolveSibling(MANIFEST.getFileName());
        writeChecksums(List.of(archive), manifest);
        Path target = DIST.resolve(archive.getFileName());
        Path backup = DIST.resolve("." + archive.getFileName() + "." + UUID.randomUUID() + ".bak");
        boolean replacing = !Files.notExists(target, LinkOption.NOFOLLOW_LINKS);
        if (replacing && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Cannot replace archive at " + target);
        }
        if (replacing) {
            replace(target, backup);
        }
        boolean installed = false;
        try {
            replace(archive, target);
            installed = true;
            replace(manifest, MANIFEST);
        } catch (IOException | RuntimeException failure) {
            try {
                if (replacing) {
                    replace(backup, target);
                } else if (installed) {
                    Files.delete(target);
                }
            } catch (IOException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
        if (replacing) {
            try {
                Files.delete(backup);
            } catch (IOException cleanup) {
                System.err.println("Previous archive retained at " + backup);
            }
        }
    }

    // Only prune completed builds marked by this helper on the same platform.
    // Older unmarked output, in-progress builds and the active Mac link are left alone.
    private static void retainBuilds(Path latest, String platform) throws IOException {
        String marker = ".footprint-build-" + platform;
        Files.createFile(latest.resolve(marker));
        var previous = new ArrayList<Path>();
        try (var dirs = Files.newDirectoryStream(TARGET, "bundle.*")) {
            for (var dir : dirs) {
                if (!dir.equals(latest) && Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                        && Files.isRegularFile(dir.resolve(marker), LinkOption.NOFOLLOW_LINKS)) {
                    previous.add(dir);
                }
            }
        }
        previous.sort(Comparator.comparingLong(p -> p.resolve(marker).toFile().lastModified()));
        for (int i = 0; i + 1 < previous.size(); i++) {
            var dir = previous.get(i);
            if (!current(dir)) {
                removeStage(dir);
            }
        }
    }

    private static boolean current(Path stage) throws IOException {
        var current = TARGET.resolve("current-macos");
        return MAC && Files.isSymbolicLink(current)
                && current.getParent().resolve(Files.readSymbolicLink(current)).normalize().equals(stage);
    }

    private static void removeStage(Path stage) {
        try {
            Files.walkFileTree(stage, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    Files.delete(file);
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException error) throws IOException {
                    if (error != null) {
                        throw error;
                    }
                    Files.delete(dir);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException blocked) {
            System.err.println("Could not remove build directory " + stage);
        }
    }

    private static void showApp(Path image) throws IOException {
        if (!MAC) {
            System.out.println("Local app image: " + image);
            return;
        }
        // Point the parent directory at the completed build. The .app itself stays
        // a real bundle that Finder can launch or copy, even while we build again.
        Path current = TARGET.resolve("current-macos");
        if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(current)) {
            Path stage = image.getParent();
            Path link = Files.createSymbolicLink(stage.resolve("current-macos"), stage.getFileName());
            Files.move(link, current, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            image = current.resolve(image.getFileName());
        }
        String path = image.toAbsolutePath().toString();
        System.out.println("Double-click Footprint.app in Finder at " + path);
        System.out.println("Or run this command in Terminal");
        System.out.println("open '" + path.replace("'", "'\\''") + "'");
    }

    static void run(ProcessBuilder command, int timeout) throws Exception {
        var process = command.start();
        if (!process.waitFor(timeout, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new IOException(command.command().getFirst() + " timed out");
        }
        if (process.exitValue() != 0) {
            throw new IOException(command.command().getFirst() + " exited " + process.exitValue());
        }
    }

    private static Path icon(Path stage) throws IOException {
        if (MAC) {
            return ICON.resolve("Footprint.icns");
        }
        Path png = ICON.resolve("Footprint.png");
        if (!WINDOWS) {
            return png;
        }
        // A 256 px PNG is a valid ICO payload. Keep one shared source for Windows and Linux.
        byte[] image = Files.readAllBytes(png);
        var ico = ByteBuffer.allocate(22 + image.length).order(ByteOrder.LITTLE_ENDIAN);
        ico.putShort((short) 0).putShort((short) 1).putShort((short) 1);
        ico.putInt(0).putShort((short) 1).putShort((short) 32).putInt(image.length).putInt(22).put(image);
        return Files.write(stage.resolve("Footprint.ico"), ico.array());
    }
}

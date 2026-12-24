import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarFile;
import java.util.zip.CRC32;
import java.util.zip.CheckedInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/** Validate native launchers, runtimes and application payloads before writing checksums. */
final class ArchiveVerifier {
    private record Layout(String image, String app, String launcher, String runtime, String jvm) {}

    static Path extractAndVerify(Path archive, PackageApp.Version version, Path destination) throws Exception {
        String prefix = "footprint-" + version.project() + "-";
        String target = archive.getFileName().toString().substring(prefix.length());
        var layout = switch (target) {
            case "windows-x64.zip", "windows-arm64.zip" -> new Layout("Footprint", "app",
                    "Footprint.exe", "runtime", "bin/server/jvm.dll");
            case "macos-x64.tar.gz", "macos-arm64.tar.gz" -> new Layout("Footprint.app", "Contents/app",
                    "Contents/MacOS/Footprint", "Contents/runtime/Contents/Home", "lib/server/libjvm.dylib");
            case "linux-x64.tar.gz", "linux-arm64.tar.gz" -> new Layout("Footprint", "lib/app",
                    "bin/Footprint", "lib/runtime", "lib/server/libjvm.so");
            default -> throw new IOException("Unsupported package target in " + archive);
        };
        if (target.endsWith(".zip")) {
            unzip(archive, destination);
        } else {
            PackageApp.run(new ProcessBuilder("tar", "-xzf", archive.toString(), "-C", destination.toString())
                    .inheritIO(), 900);
        }
        Path image = destination.resolve(layout.image);
        Path app = image.resolve(layout.app);
        Path runtime = image.resolve(layout.runtime);
        Path modules = runtime.resolve("lib/modules");
        if (!Files.isRegularFile(modules, LinkOption.NOFOLLOW_LINKS) || Files.size(modules) == 0) {
            throw new IOException("Missing or empty runtime lib/modules in " + archive);
        }
        for (Path file : List.of(image.resolve(layout.launcher), runtime.resolve(layout.jvm))) {
            try (var input = Files.newInputStream(file)) {
                String actual = nativePlatform(input);
                if (!target.startsWith(actual + ".")) {
                    throw new IOException(file + " is " + actual + " in " + archive);
                }
            }
        }
        verifyVersion(archive, app, version, target.startsWith("macos-"));
        verifyJar(archive, app.resolve("core.jar"), version.coreJar());
        verifyJar(archive, app.resolve("desktop.jar"), version.desktopJar());
        return image;
    }

    private static void unzip(Path archive, Path destination) throws IOException {
        try (var zip = new ZipFile(archive.toFile())) {
            for (var entries = zip.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                Path file = destination.resolve(entry.getName()).normalize();
                if (!file.startsWith(destination)) {
                    throw new IOException("Invalid ZIP path " + entry.getName() + " in " + archive);
                }
                if (entry.isDirectory()) {
                    copyEntry(zip, entry, OutputStream.nullOutputStream());
                    Files.createDirectories(file);
                } else {
                    Files.createDirectories(file.getParent());
                    try (var output = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW)) {
                        copyEntry(zip, entry, output);
                    }
                }
            }
        }
    }

    private static void copyEntry(ZipFile zip, ZipEntry entry, OutputStream output) throws IOException {
        var crc = new CRC32();
        try (var input = new CheckedInputStream(zip.getInputStream(entry), crc)) {
            long size = input.transferTo(output);
            if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                throw new ZipException("Invalid entry " + entry.getName() + " in " + zip.getName());
            }
        }
    }

    private static void verifyVersion(Path archive, Path app, PackageApp.Version version, boolean mac)
            throws IOException {
        var options = Files.readAllLines(app.resolve("Footprint.cfg"));
        if (!options.contains("java-options=-Djpackage.app-version=" + version.release())
                || !options.contains("java-options=-Dfootprint.version=" + version.project())) {
            throw new IOException("Wrong launcher version in " + archive);
        }
        if (mac) {
            String plist = Files.readString(app.resolveSibling("Info.plist")).replaceAll(">\\s+<", "><");
            if (!plist.contains("<key>CFBundleShortVersionString</key><string>" + version.release() + "</string>")
                    || !plist.contains("<key>CFBundleVersion</key><string>" + version.release() + "</string>")) {
                throw new IOException("Wrong bundle version in " + archive);
            }
        }
    }

    private static void verifyJar(Path archive, Path jar, Path expected) throws Exception {
        try {
            if (!payload(expected).equals(payload(jar))) {
                throw new IOException(jar + " differs from the verified build. Rebuild " + archive);
            }
        } catch (ZipException corrupt) {
            throw new IOException("Invalid JAR for " + jar + " in " + archive, corrupt);
        }
    }

    private static String nativePlatform(InputStream input) throws IOException {
        var header = ByteBuffer.wrap(input.readNBytes(64)).order(ByteOrder.LITTLE_ENDIAN);
        if (header.remaining() < 64) {
            throw new IOException("Truncated executable header");
        }
        int magic = header.getInt(0);
        if (magic == 0x464c457f && header.get(4) == 2 && header.get(5) == 1) { // ELF64, e_machine
            return switch (header.getShort(18)) {
                case 62 -> "linux-x64";
                case 183 -> "linux-arm64";
                default -> throw new IOException("Unsupported ELF machine");
            };
        }
        if (magic == 0xfeedfacf) { // Mach-O 64, cputype
            return switch (header.getInt(4)) {
                case 0x01000007 -> "macos-x64";
                case 0x0100000c -> "macos-arm64";
                default -> throw new IOException("Unsupported Mach-O CPU");
            };
        }
        if (header.getShort(0) == 0x5a4d) { // MZ, e_lfanew points to the PE signature and COFF machine
            int offset = header.getInt(60);
            if (offset < 64) {
                throw new IOException("Invalid PE offset");
            }
            input.skipNBytes(offset - 64);
            var pe = ByteBuffer.wrap(input.readNBytes(6)).order(ByteOrder.LITTLE_ENDIAN);
            if (pe.remaining() < 6 || pe.getInt(0) != 0x4550) {
                throw new IOException("Invalid PE signature");
            }
            return switch (Short.toUnsignedInt(pe.getShort(4))) {
                case 0x8664 -> "windows-x64";
                case 0xaa64 -> "windows-arm64";
                default -> throw new IOException("Unsupported PE machine");
            };
        }
        throw new IOException("Unknown executable format");
    }

    // Compare classes and resources across builds, ignoring timestamps and Maven metadata.
    private static Map<String, String> payload(Path file) throws Exception {
        try (var jar = new JarFile(file.toFile())) {
            var entries = new TreeMap<String, String>();
            var digest = MessageDigest.getInstance("SHA-256");
            var output = new DigestOutputStream(OutputStream.nullOutputStream(), digest);
            for (var it = jar.entries(); it.hasMoreElements();) {
                var entry = it.nextElement();
                String name = entry.getName();
                if (entry.isDirectory()) {
                    continue;
                }
                copyEntry(jar, entry, output);
                String hash = HexFormat.of().formatHex(digest.digest());
                if (name.equals(JarFile.MANIFEST_NAME) || name.startsWith("META-INF/maven/")) {
                    continue;
                }
                if (entries.put(name, hash) != null) {
                    throw new ZipException("Duplicate entry " + name);
                }
            }
            if (entries.isEmpty()) {
                throw new IOException("Missing application payload");
            }
            return entries;
        }
    }
}

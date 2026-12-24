import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Package the standalone HTML pages and optionally insert versioned downloads. */
final class BuildSite {
    private static final Path SITE = Path.of("site"); // Standalone source pages
    private static final Path OUTPUT = Path.of("target/site"); // Self-contained Pages artifact

    // Local pages share the README media and desktop icon. Pages serves its own copies.
    private static final Map<String, String> MEDIA = Map.of(
            "assets/explore.mp4", "explore.mp4",
            "assets/space.png", "images/space.png",
            "assets/pictures.png", "images/pictures.png",
            "assets/film-scans.png", "images/film-scans.png",
            "assets/file-types.png", "images/file-types.png",
            "footprint-desktop/src/main/packaging/Footprint.png", "images/footprint.png");

    public static void main(String[] args) throws IOException {
        String tag = args.length == 0 ? "" : args[0];
        if (args.length > 1 || !tag.isEmpty() && !tag.matches("v[0-9]+\\.[0-9]+\\.[0-9]+")) {
            throw new IllegalArgumentException("Usage: java scripts/BuildSite.java [v1.0.0]");
        }

        String downloads = tag.isEmpty() ? "" : downloads(tag);
        Files.createDirectories(OUTPUT.resolve("icons"));
        Files.createDirectories(OUTPUT.resolve("images"));
        for (String file : List.of("footprint.css", "icons/macos.svg", "icons/windows.svg", "icons/linux.svg")) {
            Files.copy(SITE.resolve(file), OUTPUT.resolve(file), REPLACE_EXISTING);
        }
        for (var asset : MEDIA.entrySet()) {
            Files.copy(Path.of(asset.getKey()), OUTPUT.resolve(asset.getValue()), REPLACE_EXISTING);
        }

        for (String file : List.of("index.html", "documentation.html", "install.html")) {
            String html = Files.readString(SITE.resolve(file));
            for (var asset : MEDIA.entrySet()) {
                html = html.replace("../" + asset.getKey(), asset.getValue());
            }
            if (!tag.isEmpty()) {
                html = replaceSection(html, "action", "Download Footprint");
                html = replaceSection(html, "downloads", downloads);
            }
            Files.writeString(OUTPUT.resolve(file), html);
        }
        System.out.println("Built " + OUTPUT.resolve("index.html"));
    }

    private static String replaceSection(String html, String name, String content) {
        return html.replaceFirst("(?s)<!-- " + name + " -->.*?<!-- /" + name + " -->",
                Matcher.quoteReplacement(content.strip()));
    }

    private static String downloads(String tag) throws IOException {
        String files = "https://github.com/absketches/footprint/releases/download/" + tag;
        return Files.readString(SITE.resolve("downloads.html.template")).replace("{{tag}}", tag)
                .replace("{{files}}", files)
                .replace("{{archive}}", files + "/footprint-" + tag.substring(1));
    }
}

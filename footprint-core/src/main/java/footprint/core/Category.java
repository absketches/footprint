package footprint.core;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public enum Category {
    IMAGES("Images", "jpg jpeg heic heif avif gif png svg raw dng nef cr2 webp tiff tif bmp"),
    VIDEO("Video", "mov mp4 webm avi m4v mkv mts mpg mpeg"),
    AUDIO("Audio", "mp3 aac m4a wav ogg flac aiff opus"),
    DOCUMENTS("Documents", "pdf txt md rtf csv doc docx xls xlsx ppt pptx odt key pages numbers epub"),
    ARCHIVES("Archives", "zip rar tar gz tgz bz2 xz 7z"),
    CODE("Code", "java kt js ts tsx jsx py cpp c h rs rb swift sh html css go json xml yaml yml"),
    APPS("Installers & apps", "pkg msi exe apk deb rpm appimage"),
    DISK_IMAGES("Disk images", "img iso dmg vhd vhdx vdi vmdk qcow qcow2 sparseimage"),
    OTHER("Other", "");

    private final String label; // Name shown in the file type filter
    private final String extensions; // Space-separated filename suffixes
    private static final Map<String, Category> BY_EXTENSION = extensions(); // Shared lookup for all scans

    Category(String label, String extensions) {
        this.label = label;
        this.extensions = extensions;
    }

    private static Map<String, Category> extensions() {
        var types = new HashMap<String, Category>();
        for (var type : values()) {
            for (var extension : type.extensions.split(" ")) {
                types.put(extension, type);
            }
        }
        return Map.copyOf(types);
    }

    @Override
    public String toString() {
        return label;
    }

    public static Category of(String name) {
        // Docker Desktop's sparse VM disk shares its suffix with camera originals.
        if (name.equalsIgnoreCase("Docker.raw")) {
            return DISK_IMAGES;
        }
        int dot = name.lastIndexOf('.');
        if (dot <= 0 || dot == name.length() - 1) {
            return OTHER;
        }
        String suffix = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return BY_EXTENSION.getOrDefault(suffix, OTHER);
    }
}

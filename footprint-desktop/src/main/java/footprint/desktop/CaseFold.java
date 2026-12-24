package footprint.desktop;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Unicode default full case folding for comparisons. The original paths stay untouched. */
final class CaseFold {
    private CaseFold() {
    }

    static String key(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) > 127) {
                return unicodeKey(text);
            }
        }
        return text.toLowerCase(Locale.ROOT);
    }

    private static String unicodeKey(String text) {
        String input = Normalizer.normalize(text, Normalizer.Form.NFD);
        var result = new StringBuilder(input.length());
        for (int i = 0; i < input.length();) {
            int code = input.codePointAt(i);
            String mapping = Unicode.fold.get(code);
            if (mapping == null) {
                result.appendCodePoint(code);
            } else {
                result.append(mapping);
            }
            i += Character.charCount(code);
        }
        return Normalizer.normalize(result, Normalizer.Form.NFC);
    }

    // Load once, on the first non-ASCII comparison. C + F are the default full mappings.
    private static final class Unicode {
        static final Map<Integer, String> fold = load(); // Code point to search text

        private static Map<Integer, String> load() {
            var mappings = new HashMap<Integer, String>();
            var data = CaseFold.class.getResourceAsStream("unicode/CaseFolding.txt");
            try (var reader = new BufferedReader(new InputStreamReader(data, StandardCharsets.UTF_8))) {
                for (String line; (line = reader.readLine()) != null;) {
                    if (line.isEmpty() || line.startsWith("#")) {
                        continue;
                    }
                    var fields = line.split("; ", 4);
                    if (!fields[1].equals("C") && !fields[1].equals("F")) {
                        continue;
                    }
                    var value = new StringBuilder();
                    for (String hex : fields[2].split(" ")) {
                        value.appendCodePoint(Integer.parseInt(hex, 16));
                    }
                    mappings.put(Integer.parseInt(fields[0], 16), value.toString());
                }
            } catch (IOException e) {
                throw new ExceptionInInitializerError(e);
            }
            return Map.copyOf(mappings);
        }
    }
}

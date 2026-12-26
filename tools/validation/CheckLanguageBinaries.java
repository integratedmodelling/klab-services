import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.jar.JarFile;
import java.util.regex.Pattern;

/** Build-only check for Eclipse compiler problem methods, which link but throw Error when called. */
public class CheckLanguageBinaries {
  public static void main(String[] args) throws IOException {
    boolean observable = false;
    for (String path : args[0].split(Pattern.quote(File.pathSeparator))) {
      var file = new File(path);
      if (!file.getName().endsWith(".jar")) continue;
      try (var jar = new JarFile(file)) {
        observable |= jar.getEntry(
            "org/integratedmodelling/languages/api/SemanticSyntax$ConceptData.class") != null;
        var entries = jar.entries();
        while (entries.hasMoreElements()) {
          var entry = entries.nextElement();
          if (!entry.getName().endsWith(".class")) continue;
          try (var input = jar.getInputStream(entry)) {
            // Both the singular and plural ECJ diagnostics have this ASCII prefix.
            if (new String(input.readAllBytes(), StandardCharsets.ISO_8859_1)
                .contains("Unresolved compilation problem")) {
              throw new IllegalStateException("Eclipse compiler error in " + file + "!/" + entry.getName()
                  + ". Rebuild klab-languages in a clean checkout and refresh the snapshot.");
            }
          }
        }
      }
    }
    if (!observable) throw new IllegalStateException("Missing Observable language binary on the Resources classpath");
  }
}

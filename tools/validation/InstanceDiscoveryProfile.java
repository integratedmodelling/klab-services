package org.integratedmodelling.klab.services.resources;

import io.github.classgraph.ClassGraph;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import org.integratedmodelling.klab.api.services.runtime.extension.Instance;

/** Compare the distribution's unfiltered annotation scan with artifact-indexed discovery. */
public final class InstanceDiscoveryProfile {
  private record Match(List<String> classes, int visible) {}

  private static Match scan(List<Path> jars, String... packages) {
    try (var result = new ClassGraph().overrideClasspath(jars)
        .enableAnnotationInfo().acceptPackages(packages).scan()) {
      return new Match(result.getClassesWithAnnotation(Instance.class).getNames(),
          result.getAllClasses().size());
    }
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 1) throw new IllegalArgumentException("Expected a Resources distribution directory");
    List<Path> jars;
    try (var files = Files.list(Path.of(args[0]))) {
      jars = files.filter(p -> p.toString().endsWith(".jar")).sorted().toList();
    }
    if (jars.isEmpty()) throw new IllegalArgumentException("No distribution JARs");
    var directory = Files.createTempDirectory("klab-instance-profile-");
    var cache = directory.resolve("instances.json");
    var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    List<String> expected = null;
    long[] baseline = new long[3], indexed = new long[3];
    try {
      for (String id : List.of("A0", "B0", "A1", "B1", "B2", "A2", "A3", "B3")) {
        boolean useIndex = id.startsWith("B");
        int trial = id.charAt(1) - '0';
        long start = System.nanoTime(), cpu = os.getProcessCpuTime();
        InstanceDiscovery.Result index = null;
        Match match;
        if (useIndex) {
          index = InstanceDiscovery.discover(cache, new ClassGraph().overrideClasspath(jars));
          match = index.packages().isEmpty() ? new Match(List.of(), 0)
              : scan(jars, index.packages().toArray(String[]::new));
        } else {
          match = scan(jars);
        }
        long wallMs = (System.nanoTime() - start) / 1_000_000;
        long cpuMs = (os.getProcessCpuTime() - cpu) / 1_000_000;
        if (expected == null) expected = match.classes();
        if (!expected.equals(match.classes())) throw new AssertionError("Different annotations in " + id);
        System.out.printf(Locale.ROOT,
            "%s jars=%d wallMs=%d processMs=%d visible=%d matches=%d %s%n",
            id, jars.size(), wallMs, cpuMs, match.visible(), expected.size(), index == null ? "" : index);
        if (trial > 0) {
          if (useIndex && (index.reused() != index.artifacts() || index.classFilesRead() != 0))
            throw new AssertionError("Unexpected work on unchanged JARs");
          (useIndex ? indexed : baseline)[trial - 1] = wallMs;
        }
      }
      Arrays.sort(baseline);
      Arrays.sort(indexed);
      System.out.println("medianMs baseline=" + baseline[1] + " indexed=" + indexed[1]);
    } finally {
      Files.deleteIfExists(cache);
      Files.deleteIfExists(directory);
    }
  }
}

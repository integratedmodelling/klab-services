package org.integratedmodelling.klab.services.reasoner.internal;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import org.eclipse.jgit.lib.ObjectId;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl;
import org.integratedmodelling.klab.api.services.Authority;

/**
 * Replay publication from a trusted local capture with one authority repository.
 * Use a disposable user home. Never run this with downloaded provider archives.
 */
public final class CapturedWorldviewProfile {
  public static void main(String[] args) throws Exception {
    if (args.length != 2)
      throw new IllegalArgumentException("Expected a fixture directory and a local authority Git repository");
    var fixture = Path.of(args[0]);
    var mapper = JacksonConfiguration.newObjectMapper();
    var views = mapper.readValue(Files.readAllBytes(fixture.resolve("world.json")), Worldview[].class);
    if (views.length != 1) throw new IllegalArgumentException("Provide one complete worldview");
    var world = views[0];
    var saved = fixture.resolve("catalog.json");
    var catalog = CapturedAuthorityCatalog.readPersistent(saved, true);
    var requests = mapper.readTree(Files.readAllBytes(saved)).path("validatedRequests");
    var store = new AuthorityGitRepository(Path.of(args[1]), "");
    var ref = ObjectId.fromString(Files.readString(fixture.resolve("ref.txt")).trim());

    // Restore precisely the configuration and codelists used to create the catalog.
    // Leave every declaration, identity and diagnostic in the Resources response intact.
    for (var statement : world.allConceptStatements()) {
      var name = statement.getAuthorityRequired();
      if (name == null) continue;
      var request = mapper.readValue(requests.required(name).binaryValue(), Authority.ConfigurationRequest.class);
      if (!request.rootIdentity().equals(statement.getNamespace() + ":" + statement.getUrn()))
        throw new IllegalArgumentException("Configuration does not match the captured root for " + name);
      ((KimConceptStatementImpl) statement).setAuthorityParameters(new LinkedHashMap<>(request.parameters()));
      if (request.parameters().get("repository") != null) {
        var path = "authorities/" + request.parameters().get("urn") + "/"
            + world.getUrn() + "/" + name + "/codelists.json";
        var lists = store.read(ref, path);
        statement.getMetadata().put("authority.repository.document",
            lists.json() == null ? "{\"format\":1,\"codelists\":{}}" : lists.json());
        var namespaces = new TreeMap<String, String>();
        lists.document().codelists().keySet().forEach(key -> namespaces.put(key, key));
        statement.getMetadata().put(KimConceptStatement.REPOSITORY_CODELIST_NAMESPACES, namespaces);
      }
    }
    if (!world.getAuthorityBindings().stream().allMatch(catalog::supports))
      throw new IllegalArgumentException("Missing authority capture");

    var core = new LinkedHashMap<String, byte[]>();
    try (var entries = Files.list(fixture.resolve("knowledge"))) {
      for (var file : entries.filter(p -> p.toString().endsWith(".owl")).toList())
        core.put(file.getFileName().toString(), Files.readAllBytes(file));
    }
    var locators = new HashMap<String, String>();
    for (var ontology : world.getOntologies())
      for (var imported : ontology.getOwlImports()) locators.put(imported.getFirst(), imported.getSecond());

    var scratch = Files.createTempDirectory("klab-profile-");
    var factory = new SemanticEnvironmentFactory(scratch, core, locators, Map.of(), catalog);
    var input = factory.capture(world);
    System.out.printf("sources=%d core=%d bindings=%d beans=%s diagnostics=%d%n",
        input.sourceHashes().size(), core.size(), world.getAuthorityBindings().size(),
        input.beanStatus(), input.diagnostics().size());
    var cpu = ManagementFactory.getThreadMXBean();
    if (!cpu.isCurrentThreadCpuTimeSupported()) throw new UnsupportedOperationException("No thread CPU timer");
    var wallMs = new long[3];
    var cpuMs = new long[3];
    for (int trial = 0; trial <= wallMs.length; trial++) {
      var start = System.nanoTime();
      var threadStart = cpu.getCurrentThreadCpuTime();
      var result = factory.build(input, () -> false);
      var elapsed = (System.nanoTime() - start) / 1_000_000;
      var thread = (cpu.getCurrentThreadCpuTime() - threadStart) / 1_000_000;
      System.out.printf("trial=%d wallMs=%d cpuMs=%d status=%s diagnostics=%d%n",
          trial, elapsed, thread, result.logicalStatus(), result.diagnostics().size());
      try (var state = result.state()) {
        if (state == null || result.logicalStatus() != CandidatePublicationCoordinator.LogicalStatus.VALID
            || !result.diagnostics().isEmpty())
          throw new IllegalStateException("Publication failed. Exclude the incomplete series");
        var actor = state.actor();
        System.out.println("metrics=" + actor.owl().compilationMetrics());
        System.out.println("staging=" + actor.declarationStagingMetrics());
        System.out.println("caches=" + actor.semanticCacheMetrics());
      }
      if (trial > 0) {
        wallMs[trial - 1] = elapsed;
        cpuMs[trial - 1] = thread;
      }
      Thread.sleep(100);
    }
    Arrays.sort(wallMs);
    Arrays.sort(cpuMs);
    System.out.printf("warmMedianMs=%d warmMedianCpuMs=%d%n", wallMs[1], cpuMs[1]);
  }
}

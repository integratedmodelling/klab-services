package org.integratedmodelling.klab.services.reasoner.internal;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.IntSupplier;
import org.integratedmodelling.common.data.jackson.JacksonConfiguration;
import org.integratedmodelling.klab.api.knowledge.Worldview;
import org.integratedmodelling.klab.api.lang.kim.KimConceptStatement;
import org.integratedmodelling.klab.api.lang.kim.impl.KimConceptStatementImpl;
import org.integratedmodelling.klab.api.services.AuthorityConfigurationException;

/** Resolves the moving ChecklistBank alias before an owned worldview enters admission. */
final class LatestTaxaRelease {
  static final String PIN_METADATA = "semantic.taxa.release";
  private static final String TAXA = "klab.authority.taxa";
  private static final String CHECKLIST_BANK = "https://api.checklistbank.org";
  private static final int MAX_METADATA_BYTES = 64 * 1024;

  private final IntSupplier discover;
  private Integer selected;

  LatestTaxaRelease() {
    this(LatestTaxaRelease::discover);
  }

  LatestTaxaRelease(IntSupplier discover) {
    this.discover = discover;
  }

  synchronized void pin(Worldview owned, boolean refresh, boolean starting) {
    owned.getMetadata().remove(PIN_METADATA);
    var declarations = new ArrayList<KimConceptStatement>();
    for (var binding : owned.getAuthorityBindings()) {
      if (!TAXA.equals(binding.provider().urn())) continue;
      for (var ontology : owned.getOntologies()) {
        if (!binding.sourceOntology().equals(ontology.getUrn())) continue;
        var declaration = find(ontology.getStatements(), binding.localId(), binding.rootIdentity());
        if (declaration != null && "latest".equals(declaration.getAuthorityParameters().get("datasetKey"))) {
          declarations.add(declaration);
        }
        break;
      }
    }
    if (declarations.isEmpty()) return;
    for (var declaration : declarations) {
      var endpoint = declaration.getAuthorityParameters().getOrDefault("endpoint", CHECKLIST_BANK);
      if (!(endpoint instanceof String url) || !CHECKLIST_BANK.equals(url.replaceFirst("/+$", ""))) {
        throw new AuthorityConfigurationException(
            "TAXA datasetKey latest requires the public ChecklistBank endpoint",
            "Use a numeric datasetKey with a custom endpoint, or remove the endpoint override");
      }
    }
    if (refresh || (starting && selected == null)) selected = discover.getAsInt();
    if (selected == null) {
      throw new AuthorityConfigurationException("TAXA datasetKey latest has no selected release",
          "Reload the worldview to select and validate the latest release");
    }
    for (var declaration : declarations) {
      var parameters = new LinkedHashMap<>(declaration.getAuthorityParameters());
      parameters.put("datasetKey", selected);
      ((KimConceptStatementImpl) declaration).setAuthorityParameters(parameters);
    }
    owned.getMetadata().put(PIN_METADATA, selected);
  }

  private static KimConceptStatement find(List<KimConceptStatement> statements, String name, String root) {
    for (var statement : statements) {
      if (name.equals(statement.getAuthorityRequired())
          && root.equals(statement.getNamespace() + ":" + statement.getUrn())) {
        return statement;
      }
      var child = find(statement.getChildren(), name, root);
      if (child != null) return child;
    }
    return null;
  }

  private static int discover() {
    try {
      var connection = (HttpURLConnection) URI.create(CHECKLIST_BANK + "/dataset/3LXR/simple")
          .toURL().openConnection();
      connection.setConnectTimeout(5000);
      connection.setReadTimeout(10000);
      connection.setInstanceFollowRedirects(false);
      connection.setRequestProperty("Accept", "application/json");
      try {
        int status = connection.getResponseCode();
        if (status != 200) {
          throw new IllegalStateException("ChecklistBank latest Extended Release lookup returned HTTP " + status);
        }
        try (var body = connection.getInputStream()) {
          var bytes = body.readNBytes(MAX_METADATA_BYTES + 1);
          if (bytes.length > MAX_METADATA_BYTES) {
            throw new IllegalStateException("ChecklistBank latest Extended Release metadata exceeded the size limit");
          }
          return datasetKey(JacksonConfiguration.newObjectMapper().readTree(bytes));
        }
      } finally {
        connection.disconnect();
      }
    } catch (IOException failure) {
      throw new IllegalStateException("Could not read the latest Extended Release from ChecklistBank", failure);
    }
  }

  static int datasetKey(JsonNode metadata) {
    if (metadata != null && metadata.path("sourceKey").asInt(-1) == 3
        && "xrelease".equalsIgnoreCase(metadata.path("origin").asText())
        && metadata.path("deleted").isBoolean() && !metadata.path("deleted").booleanValue()
        && metadata.path("private").isBoolean() && !metadata.path("private").booleanValue()) {
      var key = metadata.path("key");
      if (key.isIntegralNumber() && key.canConvertToInt() && key.intValue() > 0) return key.intValue();
    }
    throw new IllegalStateException("ChecklistBank did not return an available public Catalogue of Life Extended Release for 3LXR");
  }
}
